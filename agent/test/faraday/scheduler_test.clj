;; faraday-agent scheduler test: yieldable loops over a thread-keyed rap server,
;; using fakes for faraday.ensemble and jolt.microvm (no KVM/libkrun). Proves the
;; infinity properties: one sandbox per thread reused across its tool calls,
;; agents parked as data while waiting (no per-agent future), resume on result,
;; and hibernate-to-snapshot on completion.
;; Run: cd faraday-agent && jolt run test/faraday/scheduler_test.clj
(ns faraday.scheduler-test
  (:require [faraday.agent.scheduler :as sched]
            [faraday.thread :as thread]
            [faraday.rap :as rap]
            [faraday.fanout :as fanout]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]
            [faraday.ensemble :as pool]
            [jolt.microvm :as microvm]
            [clojure.test :refer [deftest is]]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- fakes -------------------------------------------------------------------
(def acquires (atom []))
(def hibernates (atom []))
(def execs (atom []))
(def next-id (atom 0))
(def busy (atom 0))
(def peak-busy (atom 0))
(def exec-gate (promise)) ;; fake-exec blocks here until the run releases it, so threads are deterministically parked at the check

(defn fake-acquire [_ request]
  (let [id (str "h" (swap! next-id inc))]
    (swap! acquires conj request)
    (swap! busy inc)
    (swap! peak-busy max @busy)
    {:id id :vm {:fake? true :vm id}}))

(defn fake-release [_ handle] :released)

(defn fake-hibernate [_ handle]
  (swap! hibernates conj (:id handle))
  (swap! busy dec)
  (str "snap_" (:id handle)))

(defn fake-restore [_ snap]
  (swap! busy inc)
  {:id (subs snap 5) :vm {:fake? true :vm (subs snap 5)}})

(defn fake-exec [_vm cmd & {:keys [timeout-ms]}]
  (swap! execs conj cmd)
  (@exec-gate)
  (Thread/sleep 100)
  {:exit 0 :stdout "ok" :stderr ""})

(defn slow-exec [_vm cmd & {:keys [timeout-ms]}]
  "The exec seam with a longer guest command, so a child's tool call lingers
  long enough to be early-stopped."
  (swap! execs conj cmd)
  (Thread/sleep 400)
  {:exit 0 :stdout "ok" :stderr ""})

(defn wait-idle
  "wait-all delivers the done-promise from inside mark-terminal!, before the
  deliver! that woke it has returned and decremented :active. Poll until the
  scheduler's live work has drained, so an idle assertion is not a race."
  [sch]
  (loop [n 60]
    (let [st (sched/stats sch)]
      (if (or (zero? (:active st)) (zero? n))
        st
        (do (Thread/sleep 50) (recur (dec n)))))))

(defn wait-parked
  "launch! returns before every thread has parked; poll until all n park,
  so the parked assertion is not a race."
  [sch n]
  (loop [k 120]
    (let [st (sched/stats sch)]
      (if (or (= n (:parked st)) (zero? k))
        st
        (do (Thread/sleep 50) (recur (dec k)))))))

;; -- the run -----------------------------------------------------------------
(with-redefs [pool/acquire fake-acquire
              pool/release fake-release
              pool/hibernate fake-hibernate
              pool/restore fake-restore
              pool/exec fake-exec
              microvm/exec fake-exec]
  (let [tmp (str (System/getProperty "java.io.tmpdir") "/sch-" (System/nanoTime))
        ledg (ledger/new-ledger {:path (str tmp "/ledger.db")})
        memo (memo/new-memo {:path (str tmp "/memo")})
        memy (memory/new-memory {:path (str tmp "/mem.db") :ledger ledg :memo memo})
        rt (fanout/new-runtime {:ledger ledg :memo memo})
        store (thread/new-store {:pool ::pool :repo-root (str tmp "/repos")})
        srv (rap/new-server {:fanout rt :run-hook (thread/rap-hook store)})
        sch (sched/new-scheduler {:srv srv :store store :rt rt :mem memy})
        manifest {:v 1 :loop-id "sch" :name "scheduler-test"
                  :agent {:kind "script"
                          :script [{:tool-call {:name "run" :args {:argv ["echo" "one"]
                                                                   :repo {:mode "direct" :host-path "/srv/repos/demo"}}}}
                                   {:tool-call {:name "run" :args {:argv ["echo" "two"]
                                                                   :repo {:mode "direct" :host-path "/srv/repos/demo"}}}}
                                   {:done {:result :complete}}]}}
        tids (sched/launch! sch {:manifest manifest :n 25})]
    (check "25 threads launched" 25 (count tids))
    (let [st (wait-parked sch 25)]
      (check "all parked after launch (data, not live)" 25 (:parked st))
      (check "none done after launch" 0 (:done st)))
    (deliver exec-gate :go) ;; let the gated execs finish so wait-all completes
    (let [outcomes (sched/wait-all sch)]
      (check "wait-all returns 25" 25 (count outcomes))
      (check "all 25 threads done" 25 (count (filter #(= :done (:status %)) outcomes)))
      (check "every result :complete" true
             (every? #(= :complete (get-in % [:outcome :result :result])) outcomes))
      (check "one acquire per thread (sandbox reused across 2 tool calls)"
             25 (count @acquires))
      (check "two execs per thread" 50 (count @execs))
      (check "repo mounted on every acquire" true
             (every? #(= "/srv/repos/demo" (get-in % [:mounts 0 :host])) @acquires))
      (check "25 hibernations on completion" 25 (count @hibernates))
      (let [st (wait-idle sch)]
        (check "25 snapshots held after completion" 25 (:snapshots st))
        (check "scheduler idle (no live work)" 0 (:active st)))
      (check "first thread's parked continuation is durable" true
             (some? (memory/restore memy (first tids))))
      (let [kinds (mapv :kind (ledger/history ledg (first tids)))]
        (check "history opens with spawn" "spawn" (first kinds))
        (check "history has 2 reports (one per tool result)" 2
               (count (filter #(= "report" %) kinds)))
        (check "history has 1 yield (completion hibernate)" 1
               (count (filter #(= "yield" %) kinds))))
      (check "peak concurrent sandboxes was 25 (pool bounds this in prod)" 25 @peak-busy))))
(println "ALL SCHEDULER TESTS PASSED")

;; ============================================================================
;; fanout scenarios from spec/fanout.feature
;;
;; The scheduler's fan-out, driven through scripted manifests: a parent whose
;; script returns {:spawn {:children [...]}}, and children carrying their own
;; manifest so they run to a terminal status without touching a VM. The pool
;; and exec seams are faked, so no KVM and no network.
;; ============================================================================

(defn child-manifest
  "A one-step child: it reports and is done, with no tool call (no VM)."
  [result]
  {:v 1 :loop-id (str "child-" result) :name "fanout-child"
   :agent {:kind "script" :script [{:done {:result result}}]}})

(defn slow-child
  "A child whose first step is a tool call, so it parks holding a sandbox while
  the exec runs; its second step ends it."
  [result]
  {:v 1 :loop-id (str "slow-" result) :name "fanout-slow"
   :agent {:kind "script"
           :script [{:tool-call {:name "run"
                                 :args {:argv ["sleep" "1"]
                                        :repo {:mode "direct" :host-path "/srv/repos/demo"}}}}
                    {:done {:result result}}]}})

(defn bad-child
  "A child whose script is not a valid action, so it ends :error."
  []
  {:v 1 :loop-id "bad" :name "fanout-bad"
   :agent {:kind "script" :script [{:nonsense 1}]}})

(defn fanout-env
  "A scheduler over a temp ledger/memo/memory. Opts are the scheduler's own
  fan-out guards (:max-depth :fanout-budget :early-stop? :cells)."
  [& opts]
  (let [tmp (str (System/getProperty "java.io.tmpdir") "/fan-" (System/nanoTime))
        ledg (ledger/new-ledger {:path (str tmp "/ledger.db")})
        memo (memo/new-memo {:path (str tmp "/memo")})
        memy (memory/new-memory {:path (str tmp "/mem.db") :ledger ledg :memo memo})
        rt (fanout/new-runtime {:ledger ledg :memo memo})
        store (thread/new-store {:pool ::pool :repo-root (str tmp "/repos")})
        srv (rap/new-server {:fanout rt :run-hook (thread/rap-hook store)})
        sched (sched/new-scheduler (into {:srv srv :store store :rt rt :mem memy} opts))]
    {:sched sched :ledg ledg :mem memy :tmp tmp}))

(defmacro with-fakes
  "Run body with the pool and exec seams faked. `exec-fn` stands in for the
  guest exec: pass slow-exec to make a child's tool call linger."
  [exec-fn & body]
  `(with-redefs [pool/acquire fake-acquire
                 pool/release fake-release
                 pool/hibernate fake-hibernate
                 pool/restore fake-restore
                 pool/exec ~exec-fn
                 microvm/exec ~exec-fn]
     ~@body))

(defn spawn-tree!
  "Launch one parent whose script is `parent-script`, wait for the whole tree,
  and return the parent's observed state beside its children's. :child-tids and
  :kids are in launch order; :fold is the parent's :subagent-results entry."
  ([env parent-script] (spawn-tree! env fake-exec parent-script))
  ([env exec-fn parent-script]
   (with-fakes exec-fn
     (let [sched (:sched env)
           manifest {:v 1 :loop-id "fan" :name "fanout-test"
                     :agent {:kind "script" :script parent-script}}
           [tid] (sched/launch! sched {:manifest manifest :n 1})
           _ (sched/wait-all sched)
           parent (sched/observe sched tid)
           tids (vec (:children parent))
           transcript (get-in parent [:outcome :transcript])
           fold (some (fn [e] (when (= :subagent-results (:role e)) (:children e)))
                      transcript)]
       {:tid tid :parent parent :child-tids tids
        :kids (mapv #(sched/observe sched %) tids)
        :transcript transcript :fold fold}))))

(deftest spawn-children
  "A parent whose step returns {:spawn {:children ..}} mints a child thread per
  task; each child runs to a terminal status, and the parent is resumed with a
  :subagent-results entry folding both outcomes."
  (let [r (spawn-tree! (fanout-env)
                       [{:spawn {:children [{:task "sub A" :manifest (child-manifest :a)}
                                            {:task "sub B" :manifest (child-manifest :b)}]}}
                        {:done {:result :complete}}])]
    (is (= 2 (count (:child-tids r))))
    (is (= [:done :done] (mapv :status (:kids r))))
    (is (= :done (:status (:parent r))))
    (is (= :complete (get-in (:parent r) [:outcome :result :result])))
    (is (= [:spawn :subagent-results :assistant] (mapv :role (:transcript r))))
    (is (= [:a :b] (mapv #(get-in % [:outcome :result :result]) (:fold r))))))

(deftest resume-all-terminal
  "The parent stays parked until every child is terminal, then resumes once
  with all three outcomes folded in."
  (let [r (spawn-tree! (fanout-env)
                       [{:spawn {:children [{:task "a" :manifest (child-manifest :a)}
                                            {:task "b" :manifest (child-manifest :b)}
                                            {:task "c" :manifest (child-manifest :c)}]}}
                        {:done {:result :complete}}])]
    (is (= 3 (count (:child-tids r))))
    (is (every? #(= :done (:status %)) (:kids r)))
    (is (= 3 (count (:fold r))))
    (is (= [:a :b :c] (mapv #(get-in % [:outcome :result :result]) (:fold r))))
    (is (= 1 (count (filter #(= :subagent-results (:role %)) (:transcript r)))))))

(deftest child-error-resume
  "A child that ends :error does not block the parent: it resumes with the
  error folded in beside the done child."
  (let [r (spawn-tree! (fanout-env)
                       [{:spawn {:children [{:task "ok" :manifest (child-manifest :ok)}
                                            {:task "bad" :manifest (bad-child)}]}}
                        {:done {:result :complete}}])]
    (is (= [:done :error] (mapv :status (:kids r))))
    (is (= :done (:status (:parent r))))
    (is (= [:done :error] (mapv :status (:fold r))))))

(deftest child-cancelled-terminal
  "An early-stopped sibling is terminal (:cancelled), so the parent resumes
  instead of waiting for it."
  (let [r (spawn-tree! (fanout-env {:early-stop? true}) slow-exec
                       [{:spawn {:children [{:task "slow" :manifest (slow-child :s1)}
                                            {:task "win" :manifest (child-manifest :win)}]}}
                        {:done {:result :complete}}])]
    (is (= [:cancelled :done] (mapv :status (:kids r))))
    (is (= :done (:status (:parent r))))
    (is (= 2 (count (:fold r))))))

(deftest speculative-early-stop
  "With :early-stop? the first :done child cancels its still-running siblings,
  and the parent resumes with the winner alone."
  (let [r (spawn-tree! (fanout-env {:early-stop? true}) slow-exec
                       [{:spawn {:children [{:task "slow1" :manifest (slow-child :s1)}
                                            {:task "slow2" :manifest (slow-child :s2)}
                                            {:task "win" :manifest (child-manifest :win)}]}}
                        {:done {:result :complete}}])]
    (is (= 3 (count (:child-tids r))))
    (is (= [:cancelled :cancelled :done] (mapv :status (:kids r))))
    (is (= :done (:status (:parent r))))))

(deftest discovery-dedup
  "Children whose tasks hash alike are deduplicated: one thread per unique
  task, however many the parent asked for."
  (let [r (spawn-tree! (fanout-env)
                       [{:spawn {:children [{:task "same" :manifest (child-manifest :a)}
                                            {:task "same" :manifest (child-manifest :b)}
                                            {:task "other" :manifest (child-manifest :c)}]}}
                        {:done {:result :complete}}])]
    (is (= 3 (count (:children (first (:transcript r)))))) ; asked for three
    (is (= 2 (count (:child-tids r))))                    ; minted two
    (is (= [:a :c] (mapv #(get-in % [:outcome :result :result]) (:fold r))))))

(deftest spawn-depth-limit
  ":max-depth bounds nesting: a spawn past the depth is rejected, and no child
  thread is minted for it."
  (let [env (fanout-env {:max-depth 1})]
    (is (thrown-with-msg? Exception #"spawn depth exceeded"
          (spawn-tree! env [{:spawn {:children [{:task "a" :manifest (child-manifest :a)}]}}
                            {:done {:result :complete}}])))))

(deftest fanout-budget
  ":fanout-budget bounds the whole tree: a spawn that would overrun it is
  rejected rather than minted."
  (let [env (fanout-env {:fanout-budget 1})]
    (is (thrown-with-msg? Exception #"fanout budget exceeded"
          (spawn-tree! env [{:spawn {:children [{:task "a" :manifest (child-manifest :a)}
                                                {:task "b" :manifest (child-manifest :b)}]}}
                            {:done {:result :complete}}])))))

(deftest child-inherits-cells
  "A child thread starts with the scheduler's :cells, so context shared with
  the parent reaches the child."
  (let [env (fanout-env {:cells [1 2 3]})
        r (spawn-tree! env [{:spawn {:children [{:task "a" :manifest (child-manifest :a)}]}}
                            {:done {:result :complete}}])]
    (is (= [1 2 3]
           (-> (get-in @(:state (:sched env)) [:threads (first (:child-tids r))])
               :loop deref :cells)))))

(deftest fanout-bounded
  "The scheduler mints every child and hands each one to the pool seam; the
  concurrency bound is the pool's, not the scheduler's. With the pool seam
  bounded to 2, no more than 2 children run a guest command at once and the
  rest wait for a slot.

  The bound sits on the exec seam, not on acquire: faraday.thread/sandbox holds
  the store's lock across fe/acquire, and that lock is per-STORE, not per-thread
  — so a child blocked waiting for a machine there wedges every other thread in
  the store (measured: two children finish their execs and then block on the
  lock, forever). faraday.thread/exec! runs the guest command outside that lock,
  so that is where a bounded pool queues without deadlocking the store."
  (let [cap 2
        sem (java.util.concurrent.Semaphore. cap)
        running (atom 0) peak (atom 0) next (atom 0)
        bounded-exec (fn [_vm cmd & _]
                       (.acquire sem)
                       (swap! running inc) (swap! peak max @running)
                       (Thread/sleep 200)
                       (swap! running dec)
                       (.release sem)
                       {:exit 0 :stdout "ok" :stderr ""})
        env (fanout-env)
        kids (mapv (fn [n] {:task (str "t" n)
                            :manifest (slow-child (keyword (str "r" n)))})
                   (range 5))]
    (with-redefs [pool/acquire (fn [_ _] {:id (str "b" (swap! next inc)) :vm {:fake? true}})
                  pool/release (fn [_ _] :released)
                  pool/hibernate (fn [_ h] (str "snap_" (:id h)))
                  pool/restore fake-restore
                  pool/exec bounded-exec microvm/exec bounded-exec]
      (let [sched (:sched env)
            manifest {:v 1 :loop-id "fan" :name "fanout-bounded"
                      :agent {:kind "script"
                              :script [{:spawn {:children kids}}
                                       {:done {:result :complete}}]}}
            [tid] (sched/launch! sched {:manifest manifest :n 1})]
        (sched/wait-all sched)
        (let [kids (mapv #(sched/observe sched %) (:children (sched/observe sched tid)))]
          (is (= 5 (count kids)))
          (is (every? #(= :done (:status %)) kids) "every child ran to a terminal status")
          (is (<= cap @peak) (str "peak concurrency was " @peak))
          (is (< @peak 5) "the bound never actually queued anything")
          (is (zero? @running) "a slot was never handed back"))))))

(let [s (clojure.test/run-tests 'faraday.scheduler-test)]
  (when-not (zero? (+ (:fail s 0) (:error s 0))) (System/exit 1)))
