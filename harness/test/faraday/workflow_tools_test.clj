;; faraday.workflow-tools-test — the writ-grounded workflow tools: the pure
;; decision core, the graph gate (tbd triangulation), the bounded runner (the
;; hang fix), and the tool surface. Mirrors run_workflow_test's style.
(ns faraday.workflow-tools-test
  (:require [faraday.harness.workflow-tools :as wt]
            [mycelium.cell :as cell]
            [clojure.test :refer [deftest is]]
            [clojure.string :as str]))

;; jolt futures run on non-daemon pool threads; flip them daemon so a
;; test that spawns one (the bounded-runner hang cell) exits with the script
(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

;; a cell that hangs forever, so the bounded runner's timeout is exercised
(defmethod cell/cell-spec :wt-test/hang [_]
  {:id :wt-test/hang
   :handler (fn [_ d] (Thread/sleep 600000) d)
   :schema {:input [:map] :output [:map]}})

;; -- the pure decision core --------------------------------------------------

(deftest drain-plan-claims-in-progress-first-then-priority
  (is (= "a" (:id (wt/drain-plan [{:id "b" :status "open" :priority "low"}
                                  {:id "a" :status "in_progress" :priority "normal"}
                                  {:id "c" :status "done" :priority "high"}])))
      "in_progress resumes before any open task, done never")
  (is (= "h" (:id (wt/drain-plan [{:id "n" :status "open" :priority "normal"}
                                  {:id "h" :status "open" :priority "high"}])))
      "high before normal among open tasks")
  (is (nil? (wt/drain-plan [{:id "d" :status "done"} {:id "x" :status "cancelled"}]))
      "no workable task -> nil"))

(deftest settle-decision-retry-budget-always-terminates
  (is (= :continue (:decision (wt/settle-decision {:outcome :done} {})))
      "done continues the loop")
  (is (= :continue (:decision (wt/settle-decision {:outcome :more} {})))
      "more continues the loop")
  (is (= :blocked (:decision (wt/settle-decision {:outcome :blocked} {})))
      "blocked ends the task")
  (is (= :retry (:decision (wt/settle-decision {:outcome :retry} {:max-retries 3 :retries 0})))
      "retry within budget re-arms")
  (is (= :blocked (:decision (wt/settle-decision {:outcome :retry} {:max-retries 2 :retries 2})))
      "retry past the budget degrades to blocked — the loop always terminates")
  (is (= :continue (:decision (wt/settle-decision {:outcome :whatever} {})))
      "an unknown outcome continues, never hangs"))

(deftest poll-decision-work-more-or-done
  (is (= :work (:decision (wt/poll-decision {:id "t"} {})))
      "a task means work")
  (is (= :more (:decision (wt/poll-decision nil {:allow-more true :round 0 :max-rounds 8})))
      "no task with budget left adds more")
  (is (= :done (:decision (wt/poll-decision nil {:allow-more false})))
      "no task without allow-more drains")
  (is (= :done (:decision (wt/poll-decision nil {:allow-more true :round 8 :max-rounds 8})))
      "round budget spent -> done"))

;; -- the graph gate ----------------------------------------------------------

(deftest graph-errors-catches-dangling-and-unreachable
  (is (empty? (wt/graph-errors wt/graph))
      "the taskboard-drain graph is sound")
  (is (seq (wt/graph-errors [[:a {:bad :nowhere}] [:b {:done :end}]]))
      "an outcome targeting a non-step is an error")
  (is (seq (wt/graph-errors [[:a {:ok :b}] [:b {:done :end}] [:c {:x :y}]]))
      "a step the entry cannot reach is an error"))

(deftest gate-workflow-passes-the-boilerplate
  (let [m (wt/manifest (wt/steps {}))]
    (is (true? (:ok (wt/gate-workflow (assoc m :graph wt/graph))))
        "the boilerplate manifest passes both gates")))

;; -- the bounded runner (the hang fix) ---------------------------------------

(deftest run-bounded-reports-timeout-instead-of-hanging
  (let [r (wt/run-bounded {:cells {:start :wt-test/hang} :pipeline [:start]}
                          {:input {} :timeout-ms 300})]
    (is (= :timeout (:status r))
        "a hung run reports :timeout — the turn is never pinned")
    (is (= 124 (:exit r)))))

(deftest run-bounded-finishes-a-terminating-run
  (let [r (wt/run-bounded {:cells {:start :wf-test-double-for-wt} :pipeline [:start]}
                          {:input {} :timeout-ms 5000})]
    ;; the cell below is registered so the pipeline is valid
    (is (contains? #{:ok :error} (:status r))
        "a terminating run returns promptly")))

(defmethod cell/cell-spec :wf-test-double-for-wt [_]
  {:id :wf-test-double-for-wt
   :handler (fn [_ d] (assoc d :x 1))
   :schema {:input [:map] :output [:map]}})

;; -- the tool surface ---------------------------------------------------------

(deftest boilerplate-runs-by-name
  (let [r (wt/tool-workflow-run nil "/tmp/definitely-not-a-project"
                                {:name "taskboard-drain" :timeout-ms 5000})]
    (is (= :ok (:status r))
        "the taskboard-drain boilerplate runs by name on an empty board")))

(deftest tool-workflow-list-shows-builtins
  (let [r (wt/tool-workflow-list "/tmp" {})]
    (is (= :ok (:status r)))
    (is (str/includes? (:stdout r) "taskboard-drain")
        "the built-in drain is listed")))

(deftest dispatch-workflow-tool-routes
  (is (some? (wt/dispatch-workflow-tool nil "/tmp" "workflow_list" {})))
  (is (nil? (wt/dispatch-workflow-tool nil "/tmp" "not_a_workflow" {}))
      "a non-workflow name dispatches to nil"))

(def summary (clojure.test/run-tests 'faraday.workflow-tools-test))
(println "workflow_tools_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
