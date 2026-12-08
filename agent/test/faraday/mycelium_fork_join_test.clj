;; faraday.mycelium-fork-join-test — UC3: the fork-join parallel merge.
;; Proves merge-parallel (the pure N-results->one deterministic merge, writ-
;; checked in mycelium_spec.clj) folds parallel cell outcomes identically no
;; matter which member finished first, AND ties it to the real scheduler seam:
;; an orchestrator spawns three named children (grep/outline/read) over the
;; same snapshot, the scheduler parks the parent as data and resumes it with
;; the folded :subagent-results, and merge-parallel merges those outcomes into
;; one name-keyed map. The scheduler concurrency itself is proven separately
;; in scheduler_fanout_test.clj (with a warm VM pool); here the children are
;; step-fn lanes, so no KVM is needed.
;; Run: cd agent && jolt run test/faraday/mycelium_fork_join_test.clj
(ns faraday.mycelium-fork-join-test
  (:require [faraday.mycelium :as myc]
            [faraday.agent.scheduler :as sched]
            [faraday.thread :as thread]
            [faraday.rap :as rap]
            [faraday.fanout :as fanout]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- merge-parallel (the pure merge fn) ----------------------------------------

;; successes key by member :name into :results
(check "merge: keys successes by name"
       {:results {:grep {:n 2} :outline {:n 3} :read {:n 4}}
        :errors []}
       (myc/merge-parallel [{:name :grep :result {:n 2}}
                            {:name :outline :result {:n 3}}
                            {:name :read :result {:n 4}}]))

;; order-independence: the same multiset merges identically no matter which
;; member finished first (the fork-join determinism guarantee)
(check "merge: order-independent (deterministic)"
       (myc/merge-parallel [{:name :grep :result {:n 2}}
                            {:name :outline :result {:n 3}}
                            {:name :read :result {:n 4}}])
       (myc/merge-parallel [{:name :read :result {:n 4}}
                            {:name :grep :result {:n 2}}
                            {:name :outline :result {:n 3}}]))

;; a failing member partitions into :errors, sorted by name, never :results
(check "merge: errors partition and sort by name"
       {:results {:grep {:n 2}}
        :errors [{:name :outline :error "boom"} {:name :read :error "nope"}]}
       (myc/merge-parallel [{:name :read :status :error :error "nope"}
                            {:name :grep :result {:n 2}}
                            {:name :outline :status :error :error "boom"}]))

;; empty input is an empty merge
(check "merge: empty is empty"
       {:results {} :errors []}
       (myc/merge-parallel []))

;; -- the scheduler seam: three named children merge deterministically ---------

;; Each child is a step-fn lane that returns its cell result from the SAME
;; snapshot (the :x value shared by every lane's closure). No tool-call, so
;; no warm VM pool is needed; the scheduler still mints the full fanout tree
;; (spawn -> children terminal -> parent resumed with :subagent-results).
(let [tmp (str (System/getProperty "java.io.tmpdir") "/fj-" (System/nanoTime))
      ledg (ledger/new-ledger {:path (str tmp "/ledger.db")})
      memo (memo/new-memo {:path (str tmp "/memo")})
      memy (memory/new-memory {:path (str tmp "/mem.db") :ledger ledg :memo memo})
      rt (fanout/new-runtime {:ledger ledg :memo memo})
      store (thread/new-store {:pool ::pool :repo-root (str tmp "/repos")})
      srv (rap/new-server {:fanout rt :run-hook (thread/rap-hook store)})
      sch (sched/new-scheduler {:srv srv :store store :rt rt :mem memy})
      snapshot {:x 5}
      lane (fn [cell n] {:task (name cell)
                         :step-fn (fn [_] {:done {:result {:cell cell :x (:x snapshot) :n n}}})})
      parent-step (fn [l]
                    (if-let [sr (some #(when (= :subagent-results (:role %)) %) (:transcript l))]
                      ;; children done: adapt each observe map to a join member
                      ;; and merge them deterministically by :cell name
                      (let [members (mapv (fn [o]
                                            (let [r (get-in o [:outcome :result :result])]
                                              {:name (:cell r) :result r :status :ok}))
                                          (:children sr))]
                        {:done {:result (myc/merge-parallel members)}})
                      {:spawn {:children [(lane :grep 2) (lane :outline 3) (lane :read 4)]}}))
      parent-tids (sched/launch! sch {:manifest {:v 1 :loop-id "join" :name "join"}
                                      :n 1 :step-fn parent-step})
      parent-tid (first parent-tids)]
  (check "one parent launched" 1 (count parent-tids))
  (let [outcomes (sched/wait-all sch)
        parent (first (filter #(= parent-tid (:thread-id %)) outcomes))
        kids (filter #(= parent-tid (:parent-id %)) outcomes)]
    (check "the whole tree is terminal (parent + 3 children)" 4 (count outcomes))
    (check "3 children ran as sibling lanes" 3 (count kids))
    (check "every child saw the same snapshot (:x 5)" true
           (every? #(= 5 (get-in % [:outcome :result :result :x])) kids))
    ;; the parent folded its children through merge-parallel: one keyed map,
    ;; each lane under its :cell name, no errors
    (check "parent merged its 3 lanes into one name-keyed map"
           {:results {:grep {:cell :grep :x 5 :n 2}
                      :outline {:cell :outline :x 5 :n 3}
                      :read {:cell :read :x 5 :n 4}}
            :errors []}
           (get-in parent [:outcome :result :result]))))

(println "ALL MYCELIUM FORK-JOIN TESTS PASSED")
