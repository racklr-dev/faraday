;; faraday.bdd.workflow-tools-steps — Gherkin steps for spec/workflow_tools.feature.
;; Every step drives a PURE function of faraday.harness.workflow-tools (the
;; drain plan, the settle/poll decisions, the graph gate) or the hermetic
;; bounded runner — no VM, no KVM, no network, no task DB.
(ns faraday.bdd.workflow-tools-steps
  (:require [faraday.harness.workflow-tools :as wt]
            [mycelium.cell :as cell]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defmethod cell/cell-spec :wt-bdd/hang [_]
  {:id :wt-bdd/hang
   :handler (fn [_ d] (Thread/sleep 600000) d)
   :schema {:input [:map] :output [:map]}})

(def defs
  [[#"^Given a board with an open high-priority task and an in-progress normal task$"
    (fn [] (swap! ctx assoc :tasks [{:id "open-high" :status "open" :priority "high"}
                                    {:id "inprog-normal" :status "in_progress" :priority "normal"}
                                    {:id "done-task" :status "done" :priority "high"}])
          true)]
   [#"^When the drain plan picks the next task$"
    (fn [] (swap! ctx assoc :picked (wt/drain-plan (:tasks @ctx))) true)]
   [#"^Then the in-progress task is claimed first$"
    (fn [] (assert! (= "inprog-normal" (:id (:picked @ctx)))
                    (str "picked: " (pr-str (:picked @ctx))))
            true)]
   [#"^Given a task whose work keeps retrying$"
    (fn [] (swap! ctx assoc :result {:outcome :retry}) true)]
   [#"^When the settle decision runs past the retry budget$"
    (fn [] (swap! ctx assoc :decided (wt/settle-decision (:result @ctx)
                                                         {:max-retries 2 :retries 2}))
            true)]
   [#"^Then the task degrades to blocked instead of looping forever$"
    (fn [] (assert! (= :blocked (:decision (:decided @ctx)))
                    (str "decision: " (pr-str (:decided @ctx))))
            true)]
   [#"^Given the taskboard-drain boilerplate$"
    (fn [] (swap! ctx assoc :manifest (wt/manifest (wt/steps {}))) true)]
   [#"^When its graph and manifest are gated$"
    (fn [] (swap! ctx assoc :gate (wt/gate-workflow (assoc (:manifest @ctx) :graph wt/graph)))
            true)]
   [#"^Then both gates pass$"
    (fn [] (assert! (true? (:ok (:gate @ctx)))
                    (str "gate: " (pr-str (:gate @ctx))))
            true)]
   [#"^Given a workflow whose cell hangs forever$"
    (fn [] (swap! ctx assoc :hang {:cells {:start :wt-bdd/hang} :pipeline [:start]}) true)]
   [#"^When it runs with a short timeout$"
    (fn [] (swap! ctx assoc :ran (wt/run-bounded (:hang @ctx) {:input {} :timeout-ms 300}))
            true)]
   [#"^Then the run reports a timeout$"
    (fn [] (assert! (= :timeout (:status (:ran @ctx)))
                    (str "run: " (pr-str (:ran @ctx))))
            true)]
   [#"^Given no saved manifest in the workflows folder$"
    (fn [] (swap! ctx assoc :root "/tmp/wt-bdd-no-project") true)]
   [#"^When the taskboard-drain workflow runs by name on an empty board$"
    (fn [] (swap! ctx assoc :byname (wt/tool-workflow-run nil (:root @ctx)
                                                          {:name "taskboard-drain" :timeout-ms 5000}))
            true)]
   [#"^Then it completes with status ok$"
    (fn [] (assert! (= :ok (:status (:byname @ctx)))
                    (str "run: " (pr-str (:byname @ctx))))
            true)]])
