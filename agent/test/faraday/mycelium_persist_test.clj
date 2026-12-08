;; faraday.mycelium-persist-test — UC8: persist/resume.
;; Proves serialize-workflow-state + hydrate-workflow-state (writ-checked in
;; mycelium_spec.clj) round-trip a halted workflow state, AND ties it to the
;; real yield seam: faraday.agent.yield checkpoints a parked loop's resumable
;; subset to faraday.memory (the durable SQLite store), restore-continuation
;; loads it back, and the workflow state survives the yield -> store -> resume
;; cycle — a waiting agent is a checkpointed workflow, not a live future.
;; Run: cd agent && jolt run test/faraday/mycelium_persist_test.clj
(ns faraday.mycelium-persist-test
  (:require [faraday.mycelium :as myc]
            [faraday.agent.yield :as y]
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

;; -- the pure serialize/hydrate half ------------------------------------------

;; serialize drops the manifest + fn-valued derived fns (re-attached on resume)
(check "persist: serialize drops manifest + derived fns"
       {:session-id "s1" :data {:x 1} :status :halted}
       (myc/serialize-workflow-state
        {:session-id "s1" :manifest {:cells {}} :data {:x 1} :status :halted
         :step-fn (fn [_] nil) :goal-fn (fn [_] nil)}))

;; the live data (per-cell breaker + transcript) survives unchanged
(check "persist: serialize keeps the live data"
       {:breaker {:grep {:failures 1 :open? false}}
        :transcript [{:role :tool-result :status "ok"}]}
       (myc/serialize-workflow-state
        {:breaker {:grep {:failures 1 :open? false}}
         :transcript [{:role :tool-result :status "ok"}]
         :manifest {:cells {}}}))

;; hydrate re-attaches the manifest -> the full round-trip
(check "persist: hydrate re-attaches the manifest"
       {:session-id "s1" :data {:x 1} :status :halted :manifest {:cells {}}}
       (myc/hydrate-workflow-state
        {:session-id "s1" :data {:x 1} :status :halted}
        {:cells {}}))

;; -- the real yield seam: checkpoint -> store -> restore ----------------------

(let [tmp  (str (System/getProperty "java.io.tmpdir") "/persist-" (System/nanoTime))
      ledg (ledger/new-ledger {:path (str tmp "/ledger.db")})
      mem  (memo/new-memo {:path (str tmp "/memo")})
      memy (memory/new-memory {:path (str tmp "/mem.db") :ledger ledg :memo mem})
      ;; a parked loop in the faraday.agent.yield shape (what start! returns
      ;; after a :tool-call step): the manifest + derived step-fn/goal-fn are
      ;; the part the scheduler re-attaches on resume; everything else is data.
      l    {:thread-id "thr_persist" :manifest {:v 1 :name "wf"}
            :step-fn (fn [_] nil) :goal-fn (fn [_] nil)
            :task nil :turns 1 :transcript [{:role :user :content "go"}]
            :max-turns 32 :max-nudges 8 :nudges 0 :timeout-ms 120000
            :status :yielded :pending-call-id "c1" :pending-name :grep
            :snapshot-ref nil :outcome nil :children []}
      tid   (:thread-id l)]
  ;; checkpoint the resumable subset to the durable store, then restore it
  (y/checkpoint! memy l)
  (check "yield: checkpoint + restore round-trips the resumable subset"
         (y/resumable l)
         (y/restore-continuation memy tid {}))
  ;; resumable is manifest/fn-free and is exactly serialize's output restricted
  ;; to the resumable keys (serialize also keeps :status/:outcome, which
  ;; resumable deliberately drops as recomputed-on-resume)
  (check "yield: resumable is serialize's output over the resumable keys"
         (y/resumable l)
         (select-keys (myc/serialize-workflow-state l) (keys (y/resumable l))))
  (check "yield: the resumable subset is manifest/fn-free"
         true
         (and (not (contains? (y/resumable l) :manifest))
              (not-any? fn? (vals (y/resumable l))))))

(println "ALL MYCELIUM PERSIST TESTS PASSED")
