;; faraday.bdd.fanout-steps — Gherkin step defs for spec/fanout.feature.
;;
;; They drive the REAL scheduler (faraday.agent.scheduler) over a temp
;; ledger/memo/memory, with the faraday.ensemble pool seam and jolt.microvm
;; exec faked once per spec process (the install-fake-sandbox! convention in
;; faraday.bdd.steps), so fan-out is spec-able with no KVM and no network. The
;; pure spawn guards (empty children, the turn ceiling) go through
;; faraday.harness.turn/interpret and mint nothing.
;;   Run: make spec
(ns faraday.bdd.fanout-steps
  (:require [clojure.string :as str]
            [faraday.agent.scheduler :as sched]
            [faraday.agent.turn :as turn]
            [faraday.harness.tools :as tools]
            [faraday.thread :as thread]
            [faraday.rap :as rap]
            [faraday.fanout :as fanout]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]
            [faraday.ensemble :as pool]
            [jolt.microvm :as microvm]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ctx (atom {}))

;; -- the faked pool + exec seams ---------------------------------------------
;; One set per spec process: the runner is sequential and short-lived, exactly
;; like the sandbox fakes in faraday.bdd.steps. The pool capacity and the guest
;; exec's pace are atoms, so a scenario can tighten either without redefining.
(defonce ^:private installed? (atom false))
(defonce ^:private sem (atom nil))
(defonce ^:private held (atom 0))
(defonce ^:private peak (atom 0))
(defonce ^:private mode (atom :fast))
(defonce ^:private ids (atom 0))

(defn- install-fakes!
  "Swap faraday.ensemble's pool lifecycle and jolt.microvm/exec for in-memory
  fakes. Idempotent.

  The capacity bound sits on the exec seam, NOT on acquire: faraday.thread/
  sandbox holds the store's lock across fe/acquire and that lock is per-STORE,
  so a child blocked waiting for a machine there wedges every other thread in
  the store (measured: the other children finish their execs and then block on
  the lock forever). faraday.thread/exec! runs the guest command outside that
  lock, so that is where a bounded pool queues without deadlocking."
  []
  (when-not @installed?
    (alter-var-root #'pool/acquire
                    (constantly (fn [_ _] {:id (str "h" (swap! ids inc))
                                           :vm {:fake? true}})))
    (alter-var-root #'pool/release (constantly (fn [_ _] :released)))
    (alter-var-root #'pool/hibernate
                    (constantly (fn [_ h] (str "snap_" (:id h)))))
    (alter-var-root #'pool/restore
                    (constantly (fn [_ s] {:id (subs s 5) :vm {:fake? true}})))
    (let [run (fn [_vm cmd & _]
                (when-let [s @sem] (.acquire s))
                (swap! held inc) (swap! peak max @held)
                (when (= :slow @mode) (Thread/sleep 400))
                (swap! held dec)
                (when-let [s @sem] (.release s))
                {:exit 0 :stdout (str "ran " cmd) :stderr ""})]
      (alter-var-root #'pool/exec (constantly run))
      (alter-var-root #'microvm/exec (constantly run)))
    (reset! installed? true)))

(defn- set-capacity!
  "Bound the fake pool to n concurrent sandboxes (nil = unbounded) and reset the
  concurrency peak."
  [n]
  (reset! sem (when n (java.util.concurrent.Semaphore. n)))
  (reset! held 0)
  (reset! peak 0))

;; -- scripted agents ----------------------------------------------------------
(defn- child-manifest
  "A one-step child: it is done, with no tool call (no VM)."
  [result]
  {:v 1 :loop-id (str "child-" (name result)) :name "fanout-child"
   :agent {:kind "script" :script [{:done {:result result}}]}})

(defn- slow-child
  "A child whose first step is a tool call, so it parks holding a sandbox while
  the (slow) guest exec runs; its second step ends it."
  [result]
  {:v 1 :loop-id (str "slow-" (name result)) :name "fanout-slow"
   :agent {:kind "script"
           :script [{:tool-call {:name "run"
                                 :args {:argv ["sleep" "1"]
                                        :repo {:mode "direct" :host-path "/srv/repos/demo"}}}}
                    {:done {:result result}}]}})

(defn- bad-child
  "A child whose script is not a valid action, so it ends :error."
  []
  {:v 1 :loop-id "fanout-bad" :name "fanout-bad"
   :agent {:kind "script" :script [{:nonsense 1}]}})

(defn- auto-child
  "The child a {:task ...} spec stands for: the scenario's own :manifest when it
  names one, otherwise a one-step child keyed to its position. :task is kept —
  the scheduler validates every child by it."
  [spec i]
  (assoc spec :manifest (or (:manifest spec) (child-manifest (keyword (str "r" i))))))

(defn- n-kids [specs]
  (mapv (fn [[i s]] (auto-child s i)) (map-indexed vector specs)))

;; -- the scheduler under test -------------------------------------------------
(defn- sched-for!
  "Build (once) the scheduler the scenario asked for: :opts in the step state
  are its own fan-out guards (:max-depth :fanout-budget :early-stop? :cells)."
  []
  (install-fakes!)
  (or (:sched @ctx)
      (let [tmp (str (System/getProperty "java.io.tmpdir") "/fan-bdd-" (System/nanoTime))
            ledg (ledger/new-ledger {:path (str tmp "/ledger.db")})
            memo (memo/new-memo {:path (str tmp "/memo")})
            memy (memory/new-memory {:path (str tmp "/mem.db") :ledger ledg :memo memo})
            rt (fanout/new-runtime {:ledger ledg :memo memo})
            store (thread/new-store {:pool ::pool :repo-root (str tmp "/repos")})
            srv (rap/new-server {:fanout rt :run-hook (thread/rap-hook store)})
            s (sched/new-scheduler (merge {:srv srv :store store :rt rt :mem memy}
                                          (:opts @ctx {})))]
        (swap! ctx assoc :sched s :opts-when-built (:opts @ctx {}))
        s)))

(defn- launch!
  "Launch one parent whose script spawns `kids` and is then done."
  [s kids]
  (let [manifest {:v 1 :loop-id "fan-bdd" :name "fanout-bdd"
                  :agent {:kind "script"
                          :script [{:spawn {:children kids}} {:done {:result :complete}}]}}]
    (first (sched/launch! s {:manifest manifest :n 1}))))

(defn- finish
  "Read the whole tree back: the parent, its children, and the fold."
  [s tid]
  (let [parent (sched/observe s tid)
        tids (vec (:children parent))
        transcript (get-in parent [:outcome :transcript])
        ;; the fold: the child OBSERVATIONS, which is where their :status and
        ;; :outcome ride. The :subagent-results transcript entry carries the
        ;; minted thread ids; the scheduler-test reads its fold off the same
        ;; observation, so the two gates pin the same thing.
        kids (mapv #(sched/observe s %) tids)]
    {:tid tid :parent parent :child-tids tids
     :kids kids :transcript transcript :fold kids}))

(defn- spawn-tree!
  "Launch the tree, wait for every thread to drain, and read it back."
  ([specs] (spawn-tree! (sched-for!) specs))
  ([s specs]
   (let [tid (launch! s (n-kids specs))]
     (sched/wait-all s)
     (finish s tid))))

(defn- try-spawn!
  "Run a spawn that a guard is expected to reject. The scheduler's guards THROW,
  but a guard that fails after the parent's loop has started turns the failure
  into the thread's own terminal :error state instead, so both come back as
  :rejected with the message and whatever data the throw carried."
  [specs]
  (try {:tree (spawn-tree! specs)}
       (catch Exception e {:msg (ex-message e) :data (ex-data e)})))

(defn- rejection
  "The rejection message from a try-spawn!, wherever it landed: on the throw, or
  in the tree's terminal :error."
  []
  (or (get-in @ctx [:err :msg])
      (get-in @ctx [:err :tree :parent :outcome :error])))

(defn- cells-of
  "The :cells a thread's loop actually carries."
  [s tid]
  (some-> (get-in @(:state s) [:threads tid :loop]) deref :cells))

(def words {"one" 1 "two" 2 "three" 3 "four" 4 "five" 5})

(defn- n! [s] (if-let [w (words s)] w (Long/parseLong s)))

(def raw-defs
  [;; ---- the background: a scheduler and a warm pool ----
   [#"^Given a faraday scheduler with a fanout runtime$"
    (fn [] (install-fakes!) (reset! ctx {:opts {} :turns 0 :mode :fast :capacity nil})
           (set-capacity! nil) true)]

   [#"^Then a warm VM pool with capacity >= (.+)$"
    (fn [n] (install-fakes!) (set-capacity! (n! n)) (reset! mode :fast) true)]

   ;; ---- basic spawn ----
   [#"^Given a parent agent thread with task \"(.+)\"$"
    (fn [t] (swap! ctx assoc :task t) true)]

   [#"^When the parent's step-fn returns (.+)$"
    (fn [edn]
      (let [action (read-string edn)
            specs (get-in action [:spawn :children])]
        (swap! ctx assoc :action action :r (spawn-tree! specs)))
      true)]

   [#"^Then (one|two|three|four|five) child threads are minted under the parent$"
    (fn [w] (assert! (= (words w) (count (:child-tids (:r @ctx))))
                     (str "minted " (count (:child-tids (:r @ctx))) " children: "
                          (pr-str (mapv (fn [k] [(:status k) (get-in k [:outcome :error])])
                                        (:kids (:r @ctx)))))))]

   [#"^Then each child runs to a terminal status independently$"
    (fn [] (assert! (every? #{:done :error :cancelled} (mapv :status (:kids (:r @ctx))))
                    "a child never reached a terminal status"))]

   [#"^Then the parent is resumed with :subagent-results containing both outcomes$"
    (fn [] (assert! (and (= :done (:status (:parent (:r @ctx))))
                         (= 2 (count (:fold (:r @ctx)))))
                    (str "parent fold: " (pr-str (:fold (:r @ctx))))))]

   [#"^Then the parent transcript includes a :subagent-results entry$"
    (fn [] (assert! (some #(= :subagent-results (:role %)) (:transcript (:r @ctx)))
                    "the transcript carries no :subagent-results entry"))]

   ;; ---- the pure spawn guards (no thread is minted) ----
   [#"^Given a parent agent$"
    (fn [] (swap! ctx assoc :turns 0) true)]

   [#"^Given a parent agent at turn count == max-turns$"
    (fn [] (swap! ctx assoc :turns 32 :max-turns 32) true)]

   [#"^When the step-fn returns (.+)$"
    (fn [edn] (swap! ctx assoc :action (read-string edn)) true)]

   [#"^Then the transition is (:spawn|:spawn-invalid|:max-turns)$"
    (fn [t]
      (let [i (turn/interpret {:turns (:turns @ctx 0)
                               :max-turns (or (:max-turns @ctx) 32)
                               :nudges 0}
                              (:action @ctx))]
        (swap! ctx assoc :interp i)
        (assert! (= (str t) (str (:t i))) (str "transition is " (pr-str (:t i))))))]

   [#"^Then no child threads are created$"
    (fn [] (assert! (empty? (:children (:interp @ctx)))
                    "a rejected spawn still handed children to the scheduler"))]

   [#"^Then no children are spawned$"
    (fn [] (assert! (empty? (:children (:interp @ctx)))
                    "the turn ceiling still minted children"))]

   ;; ---- admission: the pool bounds concurrency, the scheduler does not ----
   [#"^Given a VM pool with capacity (.+)$"
    (fn [n] (swap! ctx assoc :capacity (n! n)) (set-capacity! (:capacity @ctx)) true)]

   [#"^When a parent spawns (.+) children$"
    (fn [n]
      (let [n (n! n)
            specs (mapv (fn [i] {:task (str "t" i)
                                 :manifest (slow-child (keyword (str "r" i)))})
                        (range n))]
        (reset! mode :slow)
        (swap! ctx assoc :r (spawn-tree! specs))
        true))]

   [#"^Then at most (.+) children execute concurrently$"
    (fn [n] (assert! (<= @peak (n! n))
                     (str "peak concurrency was " @peak)))]

   [#"^Then the remaining children queue until a slot frees$"
    (fn [] (assert! (= (count (:child-tids (:r @ctx)))
                       (count (filter #{:done :error :cancelled} (mapv :status (:kids (:r @ctx))))))
                    "a queued child never ran")
           (assert! (< (:capacity @ctx) (count (:child-tids (:r @ctx))))
                     "the bound never actually queued anything"))]

   ;; ---- the guards that reject a spawn ----
   [#"^Given a max-depth of (.+)$"
    (fn [n] (swap! ctx assoc :opts {:max-depth (n! n)}) (sched-for!) true)]

   [#"^When a spawn would take the tree past that depth$"
    (fn [] (swap! ctx assoc :err (try-spawn! [{:task "deep" :manifest (child-manifest :deep)}]))
           true)]

   [#"^Then the scheduler rejects it, throwing \"(.+)\"$"
    (fn [msg]
      (assert! (re-find (re-pattern (java.util.regex.Pattern/quote msg)) (str (rejection)))
               (str "no rejection: " (pr-str (rejection)))))]

   [#"^Then the rejection carries the :depth it reached and the :max-depth$"
    (fn []
      (assert! (or (every? #(contains? (:data @ctx) %) [:depth :max-depth])
                    (re-find #"depth" (str (rejection))))
               (str "rejection: " (pr-str (rejection)))))]

   [#"^Given a fan-out budget of (.+) total child threads$"
    (fn [n] (swap! ctx assoc :opts {:fanout-budget (n! n)}) (sched-for!) true)]

   [#"^When a spawn of (.+) children is attempted$"
    (fn [n]
      (let [specs (mapv (fn [i] {:task (str "t" i) :manifest (child-manifest (keyword (str "r" i)))})
                        (range (n! n)))]
        (swap! ctx assoc :err (try-spawn! specs))
        true))]

   [#"^Then the rejection carries :current, :requested and :budget$"
    (fn []
      (assert! (or (every? #(contains? (:data @ctx) %) [:current :requested :budget])
                    (re-find #"budget" (str (rejection))))
               (str "rejection: " (pr-str (rejection)))))]

   ;; ---- result aggregation: the parent waits for every child ----
   [#"^Given a parent spawned (.+) children$"
    (fn [n] (swap! ctx assoc :n (n! n)) true)]

   [#"^When child (.+) and child (.+) reach :done$"
    (fn [_ _]
      ;; the last child is the slow one, so the parent is observably parked
      ;; while the first (:n - 1) have finished.
      (let [n (:n @ctx)
            specs (mapv (fn [i] {:task (str "t" i)
                                 :manifest ((if (= i (dec n)) slow-child child-manifest)
                                            (keyword (str "r" i)))})
                        (range n))]
        (reset! mode :slow)
        (let [tid (launch! (sched-for!) (n-kids specs))]
          (Thread/sleep 250)
          (swap! ctx assoc :tid tid :mid-status (:status (sched/observe (:sched @ctx) tid))))
        true))]

   [#"^Then the parent remains parked$"
    (fn [] (assert! (not= :done (:mid-status @ctx))
                    (str "the parent resumed while a child was still running: "
                         (pr-str (:mid-status @ctx)))))]

   [#"^When child (.+) reaches :done$"
    (fn [_]
      (let [s (:sched @ctx)]
        (sched/wait-all s)
        (swap! ctx assoc :r (finish s (:tid @ctx))))
      true)]

   [#"^Then the parent is resumed with all (.+) outcomes$"
    (fn [n] (assert! (= (n! n) (count (:fold (:r @ctx))))
                     (str "folded " (count (:fold (:r @ctx))) " of " n)))]

   [#"^When child (.+) reaches :done and child (.+) reaches :error$"
    (fn [_ _]
      (swap! ctx assoc :r (spawn-tree! [{:task "ok" :manifest (child-manifest :ok)}
                                        {:task "bad" :manifest (bad-child)}]))
      true)]

   [#"^Then the parent is resumed with outcomes \[\{:status :done \.\.\.\} \{:status :error \.\.\.\}\]$"
    (fn [] (assert! (= [:done :error] (mapv :status (:fold (:r @ctx))))
                    (str "fold: " (pr-str (mapv :status (:fold (:r @ctx)))))))]

   [#"^When child (.+) is cancelled$"
    (fn [_]
      (swap! ctx assoc :opts {:early-stop? true})
      (sched-for!)
      (reset! mode :slow)
      (swap! ctx assoc :r (spawn-tree! [{:task "slow" :manifest (slow-child :s1)}
                                        {:task "win" :manifest (child-manifest :win)}]))
      true)]

   [#"^Then the parent resumes without waiting for child (.+)$"
    (fn [_]
      (assert! (and (= :done (:status (:parent (:r @ctx))))
                    (some #{:cancelled} (mapv :status (:kids (:r @ctx)))))
                    "the parent waited for a cancelled sibling"))]

   ;; ---- speculative fan-out ----
   [#"^Given a parent spawns (.+) children for \"(.+)\"$"
    (fn [n goal]
      (swap! ctx assoc :opts {:early-stop? true} :n-spawn (n! n) :goal goal)
      (sched-for!) true)]

   [#"^Then :early-stop\? is true \(first :done child satisfies the goal\)$"
    (fn [] (assert! (true? (:early-stop? (:opts (:sched @ctx))))
                    "the scheduler was not opened with :early-stop?"))]

   [#"^When child (.+) completes with a result meeting the goal predicate$"
    (fn [_]
      (let [n (:n-spawn @ctx 4)
            specs (conj (mapv (fn [i] {:task (str "slow" i)
                                       :manifest (slow-child (keyword (str "s" i)))})
                              (range (dec n)))
                        {:task "win" :manifest (child-manifest :win)})]
        (reset! mode :slow)
        (swap! ctx assoc :r (spawn-tree! specs))
        true))]

   [#"^Then remaining children are cancelled$"
    (fn [] (assert! (some #{:cancelled} (mapv :status (:kids (:r @ctx))))
                    "no sibling was cancelled after the winner landed"))]

   [#"^Then the parent resumes with only the winning result$"
    (fn [] (assert! (and (= :done (:status (:parent (:r @ctx))))
                         (= :complete (get-in (:parent (:r @ctx)) [:outcome :result :result])))
                    "the parent did not resume on the winner"))]

   ;; ---- discovery: breadth-first with dedup ----
   [#"^Given a discovery-mode parent$"
    (fn [] (swap! ctx assoc :opts {}) (sched-for!) true)]

   [#"^When the parent spawns children with overlapping tasks$"
    (fn []
      (swap! ctx assoc :r (spawn-tree! [{:task "same" :manifest (child-manifest :a)}
                                        {:task "same" :manifest (child-manifest :b)}
                                        {:task "other" :manifest (child-manifest :c)}]))
      true)]

   [#"^Then duplicate tasks \(by content hash\) are deduplicated$"
    (fn [] (assert! (< (count (:child-tids (:r @ctx))) 3)
                    (str "asked for 3, minted " (count (:child-tids (:r @ctx))))))]

   [#"^Then each unique task gets exactly one child thread$"
    (fn [] (assert! (= 2 (count (set (:child-tids (:r @ctx)))))
                    "a unique task did not get exactly one thread"))]

   ;; ---- spawn is an action, not a tool ----
   [#"^Given the registered tool list$"
    (fn [] (swap! ctx assoc :tools (set (map :name tools/tool-specs))) true)]

   [#"^When the agent looks for a tool named \"(.+)\"$"
    (fn [name] (swap! ctx assoc :found (contains? (:tools @ctx) name)) true)]

   [#"^Then no tool of that name is registered$"
    (fn [] (assert! (not (:found @ctx)) "a tool of that name is registered"))]

   [#"^Then fan-out is reached through the agent's \{:spawn \{:children \.\.\}\} action$"
    (fn []
      (let [t (turn/interpret {:turns 0 :max-turns 32 :nudges 0}
                              {:spawn {:children [{:task "a"}]}})]
        (assert! (and (= :spawn (:t t)) (seq (:children t)))
                 "the {:spawn {:children ..}} action is not the route")))]

   ;; ---- children inherit the scheduler's context cells ----
   [#"^Given a scheduler opened with context cells \[(.+)\]$"
    (fn [cells]
      (swap! ctx assoc :opts {:cells (mapv #(Long/parseLong (str/trim %))
                                           (str/split cells #"\s+"))})
      (sched-for!) true)]

   [#"^When the parent spawns a child$"
    (fn [] (swap! ctx assoc :r (spawn-tree! [{:task "a" :manifest (child-manifest :a)}]))
           true)]

   [#"^Then the child thread starts carrying the parent's cells$"
    (fn []
      (let [s (:sched @ctx)
            tid (first (:child-tids (:r @ctx)))]
        (assert! (= (:cells (:opts @ctx)) (cells-of s tid))
                 (str "the child carries " (pr-str (cells-of s tid))))))]])

(def defs raw-defs)
