;; faraday-harness gates test: the three finalization gates (march M6) reified
;; as reusable predicate hooks — pure verdicts, the counting helpers, the
;; default-gates data + seeding, the run-task! ctx injection that makes them
;; honest (able to fail), and the end-to-end green + backlog-blocked turns.
;; Hermetic: temp dir, no network, no KVM, no model.
;; Run: cd harness && jolt run test/faraday/gates_test.clj
(ns faraday.gates-test
  (:require [faraday.harness :as h]
            [faraday.harness.gates :as gates]
            [faraday.harness.main :as main]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true got))

(defn tmp-root []
  (str (System/getProperty "java.io.tmpdir") "/faraday-gates-" (System/nanoTime)))

(defn setup! []
  (let [root (tmp-root)
        _ (.mkdirs (java.io.File. (str root "/.faraday")))
        hd (h/new-harness {:path (str root "/.faraday/harness.db")})
        p (h/project-add! hd {:root-path root :name "t" :default-manifest "default"})
        rs (h/scope-add! hd {:project-id (:id p) :rel-path "" :is-root true})]
    {:root root :hd hd :project p :root-scope rs}))

;; -- pure predicates ----------------------------------------------------------
(let [pass (gates/todo-clear? {:unfinished-count 0})]
  (check "todo passes with no unfinished tasks" :pass (:verdict pass)))

(let [nudge (gates/todo-clear? {:unfinished-count 3})]
  (check "todo nudges with unfinished tasks" :nudge (:verdict nudge))
  (check-true "todo reason names the count" (str/includes? (:reason nudge) "3")))

(check "todo passes when the count is absent" :pass (:verdict (gates/todo-clear? {})))

(check "open-issues passes with no blocked tasks"
       :pass (:verdict (gates/open-issues-clear? {:blocked-count 0})))

(let [nudge (gates/open-issues-clear? {:blocked-count 2})]
  (check "open-issues nudges with blocked tasks" :nudge (:verdict nudge))
  (check-true "open-issues reason names the count" (str/includes? (:reason nudge) "2")))

(check "critic passes when no check is configured"
       :pass (:verdict (gates/critic-clear? {})))

(let [block (gates/critic-clear? {:critic-findings [{:severity :high :reason "data race"}]})]
  (check "critic blocks on a high finding" :block (:verdict block))
  (check-true "critic block names the finding" (str/includes? (:reason block) "data race")))

(let [nudge (gates/critic-clear? {:critic-findings [{:severity :medium :reason "polish"}]})]
  (check "critic nudges on a medium finding" :nudge (:verdict nudge)))

;; -- counting helpers ---------------------------------------------------------
(let [tasks [{:id "a" :status "open"}
             {:id "b" :status "in_progress"}
             {:id "c" :status "blocked"}
             {:id "d" :status "done"}]]
  (check "unfinished excludes the running task" 1 (gates/unfinished-count tasks "b"))
  (check "blocked counts blocked tasks" 1 (gates/blocked-count tasks)))

;; -- default-gates data + seeding ---------------------------------------------
(let [{:keys [hd project root-scope]} (setup!)
      seeded (gates/seed-default-gates! hd (:id project) (:id root-scope))]
  (check "three gates seeded" 3 (count seeded))
  (check-true "every seeded gate is stored"
              (every? #(some? (h/hook hd (:id %))) seeded))
  (let [res (h/resolve-hooks hd (:id project) "")]
    (check "root scope resolves the three gates" 3 (count (:hooks-vector res)))
    (check "all three are finalize pre gate hooks"
           #{"gate"} (set (map :kind (:hooks-vector res))))
    (check "two blocking + one advisory"
           #{"blocking" "advisory"} (set (map :gate (:hooks-vector res)))))
  (check "re-seeding is idempotent" 3 (count (gates/seed-default-gates! hd (:id project) (:id root-scope))))
  (check "re-seed does not duplicate" 3 (count (h/hook-list hd (:id project)))))

;; -- run-task! injects the counts the gates read ------------------------------
(def injected-ctx (atom nil))
(defn spy-gate [ctx]
  (reset! injected-ctx ctx)
  true)

(let [{:keys [root hd project]} (setup!)
      src (h/scope-add! hd {:project-id (:id project) :rel-path "src"})
      _ (h/task-add! hd {:project-id (:id project) :scope-id (:id src)
                         :title "other open" :status "open"})
      _ (h/task-add! hd {:project-id (:id project) :scope-id (:id src)
                         :title "other blocked" :status "blocked"})
      _ (reset! injected-ctx nil)
      _ (h/hook-add! hd {:project-id (:id project) :scope-id (:id src)
                         :cell :finalize :position :pre :kind :gate
                         :how {:predicate 'faraday.gates-test/spy-gate}
                         :why "spy the injected ctx" :gate :advisory})
      task (h/task-add! hd {:project-id (:id project) :scope-id (:id src) :title "run me"})
      out (main/run-task! root (:id task))]
  (check "spy saw the unfinished count" 1 (:unfinished-count @injected-ctx))
  (check "spy saw the blocked count" 1 (:blocked-count @injected-ctx))
  (check-true "turn with only the advisory spy is green" (:green? out)))

;; -- end-to-end: seeded gates, a clean backlog, a green turn -------------------
(let [{:keys [root hd project root-scope]} (setup!)
      _ (gates/seed-default-gates! hd (:id project) (:id root-scope))
      src (h/scope-add! hd {:project-id (:id project) :rel-path "src"})
      task (h/task-add! hd {:project-id (:id project) :scope-id (:id src) :title "solo"})
      out (main/run-task! root (:id task))]
  (check "solo task runs done" :done (:agent-status out))
  (check "three finalize gates ran" 3 (:hook-runs out))
  (check-true "turn is green" (:green? out))
  (check "all three verdicts pass" ["pass" "pass" "pass"]
         (sort (mapcat :verdict (:verdicts out)))))

;; -- end-to-end: a remaining backlog keeps the todo gate honest ---------------
(let [{:keys [root hd project root-scope]} (setup!)
      _ (gates/seed-default-gates! hd (:id project) (:id root-scope))
      src (h/scope-add! hd {:project-id (:id project) :rel-path "src"})
      _ (h/task-add! hd {:project-id (:id project) :scope-id (:id src)
                         :title "backlog" :status "open"})
      task (h/task-add! hd {:project-id (:id project) :scope-id (:id src) :title "run me"})
      out (main/run-task! root (:id task))]
  (check "todo gate re-enters until the nudge budget is spent" :max-turns (:agent-status out))
  (check-true "turn is not green while the backlog remains" (not (:green? out)))
  (check-true "the todo gate recorded nudges"
              (some #(= "nudge" %) (mapcat :verdict (:verdicts out)))))

(println "ALL GATES TESTS PASSED")

(shutdown-agents)
