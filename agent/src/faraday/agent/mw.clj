;; faraday.agent.mw — the nREPL middleware spine.
;; The loop-as-data manifest compiles to a middleware chain; each wrap-* is one
;; middleware, the same (fn [handler] (fn [request] ...)) shape jolt.nrepl builds
;; at load. Here the request IS the turn context, and the base handler is the
;; agent step-fn (script or model), so one chain runs unchanged over both the
;; synchronous faraday.agent/run! loop and the faraday.agent.yield state machine.
;;
;; The wrappers are pure over their opts and only call seams they are handed:
;; wrap-memory uses a faraday-memory handle, wrap-router/repair use
;; faraday.agent.model, wrap-goal/wrap-guardrails use a shared :fire! engine the
;; harness composes from its hook_runs ledger + command runner. faraday.agent.mw
;; never reaches into faraday.harness, so the dependency direction stays
;; harness -> agent.
(ns faraday.agent.mw
  "The nREPL middleware spine: a manifest + deps compiles to a step-fn chain.

  Each wrap-* is one middleware of the stack:

    wrap-history    window the transcript to the context budget
    wrap-memory     inject hot memories inline; index the thread once
    wrap-router     realize a routed model step (repair/escalate/breaker)
    wrap-repair     validate the handler's action shape (honest error on bad)
    wrap-permission one decision point, op-based rules, a why trace
    wrap-goal       the independent judge at finalization
    wrap-guardrails run the scope's per-cell pre/post hooks; every run lands
                    in hook_runs; expected-subset-ran at finalization
    wrap-taskboard  (compile-time) resolve a task's scope into loop-as-data

  compile-step-fn assembles them around the base step-fn the manifest declares."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [faraday.agent.loop :as loop]
            [faraday.agent.model :as model]
            [faraday.calculus.budget :as budget]
            [faraday.calculus.prune :as prune]
            [faraday.calculus.summary :as summary]
            [faraday.memory :as memory]
            [faraday.policy :as policy]))

(defn- fail! [msg data]
  (throw (ex-info msg (assoc data :faraday.agent.mw/error true))))

(defn- sha-hex
  "Lowercase hex SHA-256 of s (a string) — same convention as the harness DB."
  [s]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes (str s) "UTF-8"))]
    (apply str (map (fn [b] (format "%02x" (bit-and (int b) 0xff))) bs))))

;; -- the base handler ---------------------------------------------------------

(defn- base-step-fn
  "The innermost handler: the manifest's :agent spec realized as a step-fn.
  :script -> loop/manifest-agent (data-only). :model -> realized by
  wrap-router from deps :model-agent; until then it returns an honest error."
  [manifest deps]
  (let [kind (some-> manifest :agent :kind name)]
    (if (= "model" kind)
      (if (:model-agent deps)
        (fn [_ctx] {:done {:error :model-router-not-applied}})
        (fail! "manifest :agent :kind model requires deps :model-agent"
               {:agent (:agent manifest)}))
      (loop/manifest-agent manifest))))

;; -- wrap-history -------------------------------------------------------------

(defn wrap-history
  "Window the transcript to the context budget: keep the task (the first
  entry) and the last entries, so a long transcript never overflows the model
  context. opts: :window (max entries kept, task included; default 16)."
  [opts]
  (fn [handler]
    (let [k (or (:window opts) 16)]
      (fn [ctx]
        (let [t (:transcript ctx)
              n (count t)]
          (handler (if (and k (> n k))
                     (assoc ctx :transcript
                            (into [(first t)] (take-last (dec k) t)))
                     ctx)))))))

;; -- wrap-compress ------------------------------------------------------------

(defn- clip-str [s n]
  (let [s (str s)]
    (if (<= (count s) n) s (str (subs s 0 (max 1 (- n 3))) "..."))))

(declare tool-result-text)

(defn- entry-first-line [e]
  (let [t (cond
            (= :tool-result (:role e)) (tool-result-text e)
            (string? (:content e)) (:content e)
            (string? (:text e)) (:text e)
            :else (pr-str e))]
    (first (str/split-lines (str t)))))

(defn- ref-footer
  "The compaction's #N index: one line per folded entry (capped at 15), each
  citing its 1-based position in the FULL transcript, so session_recall
  {:ref \"#N\"} can re-open it. `start` is the 1-based index of `middle`'s first
  entry (the head is #1, so the first folded entry is #2)."
  [middle start]
  (let [refs (->> (map-indexed vector middle)
                  (take 15)
                  (mapv (fn [[i e]] (str "#" (+ start i) " " (clip-str (entry-first-line e) 80)))))]
    (str "\n\n(compacted " (count middle) " entries (#" start "..#" (+ start (dec (count middle)))
         "); re-open any with session_recall {:ref \"#N\"}:\n"
         (str/join "\n" refs)
         (when (> (count middle) 15)
           (str "\n… (" (- (count middle) 15) " more)"))
         ")")))

(defn default-summarize
  "Deterministic middle fold when no :summarize seam is given: the count and
  the role frequency of the folded entries. This is the no-model fallback —
  L5's circuit breaker protects a missing summarizer, so a long transcript
  still folds honestly (as a count) instead of overflowing."
  [middle]
  {:count (count middle)
   :kinds (frequencies (map :role middle))})

(defn- tool-result-text
  "The display text of a tool-result entry: its segments' content joined, or
  the entry's :text/:content. This is what prune measures and folds."
  [e]
  (let [segs (:segments e)]
    (if (seq segs)
      (str/join "\n"
                (map (fn [s]
                       (let [c (:content s)]
                         (if (string? c) c (pr-str c))))
                     segs))
      (str (or (:text e) (:content e) "")))))

(defn- prune-entry
  "Fold one entry that exceeds the prune floor into a one-line tool-specific
  summary (march M2). Only tool results prune; everything else passes through."
  [e threshold]
  (if (and (= :tool-result (:role e))
           (> (count (tool-result-text e)) threshold))
    (assoc e :segments
           [{:type "text"
             :content (prune/prune-tool-output (:name e) (tool-result-text e)
                                               :threshold threshold)}])
    e))

(defn- entry-text
  "One entry as a single prompt line: role, then the prose/tool it carries."
  [e]
  (let [role (name (or (:role e) "entry"))]
    (str role ": "
         (case (:role e)
           :tool-call (str (:name e) " " (pr-str (:args e)))
           :tool-result (str (:name e) " " (tool-result-text e))
           :subagent-results (pr-str (:children e))
           :spawn (pr-str (:children e))
           (str/trim (str (or (:content e) (:text e) "")))))))

(defn- transcript-text
  "The transcript's prose as one string for the 7-section summary prompt."
  [entries]
  (str/join "\n" (map entry-text entries)))

(defn- resolve-window
  "The token window W the compress cell measures against: an explicit
  :context-window or numeric :budget :window wins (fixed budget); otherwise
  :cfg resolves the learned/fixed belief via faraday.calculus.budget. nil =>
  unknown => no fold."
  [{:keys [budget context-window cfg]}]
  (let [w (:window budget)]
    (cond
      (and (number? context-window) (pos? context-window)) context-window
      (and (number? w) (pos? w)) w
      cfg (budget/effective-context-budget cfg)
      :else nil)))

(defn compress-entries
  "The wrap-compress fold, lifted out as a pure function so both the middleware
  and the turn loop's budget-exhaustion gate fold a transcript the same way:
  prune long tool results, summarize the middle under the summary-budget clamp,
  and return head ⊕ summary ⊕ tail. opts: :summarize ((fn [prompt] -> string);
  nil -> deterministic default-summarize), :summary-budget ((fn [tokens] ->
  budget), default summary/summary-budget), :task (the focus for the 7-section
  prompt), :policy (a RESOLVED faraday.policy map)."
  [entries & {:keys [summarize summary-budget task policy]}]
  (let [prune-bytes (or (:compaction/prune-bytes policy) 500)
        compact-action (:compaction/compact-action policy)
        summary-budget (or summary-budget summary/summary-budget)
        t (vec entries)
        pruned (mapv (fn [e]
                       (if (= :prune (compact-action {:role (:role e)
                                                      :text-len (count (tool-result-text e))}
                                                     prune-bytes))
                         (prune-entry e prune-bytes)
                         e))
                     t)
        middle (vec (butlast (rest pruned)))
        content (let [base (if summarize
                             (try
                               (summarize
                                (summary/build-summary-prompt
                                 (transcript-text middle)
                                 (summary-budget (budget/estimate-messages-tokens middle))
                                 task))
                               (catch Exception _
                                 (default-summarize middle)))
                             (default-summarize middle))
                      base-str (if (string? base) base (pr-str base))]
                  ;; cite the folded entries by their 1-based position in the
                  ;; full transcript (#1 is the kept head), so session_recall
                  ;; {:ref "#N"} can re-open any of them
                  (str base-str (ref-footer middle 2)))]
    (vec (concat [(first pruned)]
                 [{:role :compressed :content content}]
                 [(peek pruned)]))))

(defn wrap-compress
  "Token-triggered compress cell (march M1/M2/M3/M4): estimate the
  transcript's tokens (chars/4 JSON); once past :trigger·W, prune long tool
  results to one-line summaries, summarize the middle via the 7-section prompt
  under the summary-budget clamp, and fold head ⊕ summary ⊕ tail. Compress is
  a cell — its handler transforms context — while the guardrail hooks stay
  pure verdict producers around it.

  opts: :context-window (fixed token budget, wins), :budget (a budget-calc
  map; numeric :window is a fixed budget), :cfg (provider/model/context-tokens
  for the learned window), :trigger (share of W, default 0.75), :prune-bytes
  (default 500), :summarize ((fn [prompt] -> string); nil -> deterministic
  default-summarize fallback), :summary-budget ((fn [tokens] -> budget),
  default summary/summary-budget), :on-compress! ((fn [ctx] -> nil) seam
  fired once per fold, so a caller can rotate the session on compaction),
  :policy (a faraday.policy map; nil -> default, which reproduces the inline
  trigger/prune behavior below)."
  [opts]
  (fn [handler]
    (let [policy (policy/resolve-policy (:policy opts))
          trigger (or (:compaction/trigger policy) 0.75)
          should-compact (:compaction/should-compact policy)
          summarize (:summarize opts)
          on-compress! (:on-compress! opts)
          summary-budget (or (:summary-budget opts) summary/summary-budget)]
      (fn [ctx]
        (let [t (vec (:transcript ctx))
              n (count t)
              w (resolve-window opts)
              tokens (budget/estimate-messages-tokens t)]
          (if (should-compact {:tokens tokens :window w :n n} trigger)
            (do (when on-compress! (on-compress! ctx))
                (handler (assoc ctx :transcript
                                (compress-entries t
                                                  :summarize summarize
                                                  :summary-budget summary-budget
                                                  :task (:task ctx)
                                                  :policy policy))))
            (handler ctx)))))))

;; -- wrap-memory --------------------------------------------------------------

(defn wrap-memory
  "Inject hot memories inline and demote the rest to a breadcrumb index.
  opts: :memory (faraday-memory handle). On the orient step it indexes the
  thread once (ledger+memo -> FTS5), then every step carries :salient and
  :breadcrumbs for the model to read. Never throws: a missing/closed memory
  passes the context through."
  [opts]
  (fn [handler]
    (let [mem (:memory opts)
          indexed? (atom false)]
      (fn [ctx]
        (let [tid (:thread-id ctx)]
          (when (and mem tid (not @indexed?))
            (try (memory/index-thread! mem tid) (catch Exception _ nil))
            (reset! indexed? true))
          (handler (if (and mem tid)
                     (assoc ctx
                            :salient (try (memory/salient mem tid) (catch Exception _ nil))
                            :breadcrumbs (try (memory/breadcrumbs mem tid) (catch Exception _ nil)))
                     ctx)))))))

;; -- wrap-router --------------------------------------------------------------

(defn wrap-router
  "Realize a routed model step from :model-agent opts (faraday.agent.model
  opts: :providers/:role-config/:escalation-ladder). With no :model-agent the
  handler passes through unchanged (script manifests route nowhere)."
  [opts]
  (fn [handler]
    (if-let [mo (:model-agent opts)]
      (let [m (model/model-agent mo)]
        (fn [ctx] (m ctx)))
      handler)))

;; -- wrap-repair --------------------------------------------------------------

(defn wrap-repair
  "Validate the handler's action shape; on invalid return an honest
  {:done {:error :step-invalid}} instead of letting the loop treat it as an
  invalid action. The repair->escalate->circuit-break ladder itself lives in
  faraday.agent.model (wrap-router), so a weak model is repaired before this
  sees the action."
  [_opts]
  (fn [handler]
    (fn [ctx]
      (let [a (handler ctx)]
        (if (and (map? a) (model/valid-action? a))
          a
          {:done {:error :step-invalid :raw (pr-str a)}})))))

;; -- wrap-permission ----------------------------------------------------------

(defn- action-op [action]
  (cond
    (contains? action :done) :done
    (contains? action :tool-call) :tool-call
    (contains? action :tool-calls) :tool-call
    (contains? action :skip) :skip
    :else :unknown))

(defn- action-name [action]
  (or (get-in action [:tool-call :name])
      (some->> (get action :tool-calls) first :name)
      (get-in action [:done :name])
      (get-in action [:skip :name])))

(defn rule-decide
  "Default op-based permission: rules is [{:op :tool-call|:done|:skip|:unknown
  :name exact-name-or-regex :allow? bool :why string}]. First matching rule
  wins; no match allows with :default-allow. One decision point, one why."
  [rules]
  (fn [_ctx action]
    (let [op (action-op action)
          nm (action-name action)
          match? (fn [r]
                   (and (= op (:op r))
                        (or (nil? (:name r))
                            (= nm (:name r))
                            (and (instance? java.util.regex.Pattern (:name r))
                                 (re-find (:name r) (str nm))))))]
      (or (some (fn [r]
                  (when (match? r)
                    {:allow? (boolean (:allow? r))
                     :why (or (:why r) (pr-str r))}))
                rules)
          {:allow? true :why "default-allow"}))))

(defn wrap-permission
  "One decision point before the step returns. opts: :decide (fn [ctx action]
  -> {:allow? bool :why s}), default rule-decide over :rules. A denial
  returns {:done {:error :denied :why ..}}, so the loop stops honestly."
  [opts]
  (fn [handler]
    (let [decide (or (:decide opts)
                     (when (:rules opts) (rule-decide (:rules opts)))
                     (fn [_ _] {:allow? true :why "default-allow"}))]
      (fn [ctx]
        (let [a (handler ctx)
              d (try (decide ctx a)
                     (catch Exception e {:allow? false :why (str "decide threw: " (ex-message e))}))]
          (if (:allow? d)
            a
            {:done {:error :denied :why (:why d) :raw-action a}}))))))

;; -- wrap-goal ----------------------------------------------------------------

(defn wrap-goal
  "The independent judge. With a :goal-fn it rules BEFORE each step: met stops
  the loop as {:done {:result :goal-met :goal-met true}} (firing the judge cell's
  hooks), so a goal-met stop still finalizes through the guardrails. When the
  agent itself returns :done, the judge annotates the unmet verdict. Bounded by
  the loop's max-turns. With no :goal-fn it passes through."
  [opts]
  (fn [handler]
    (let [goal (:goal-fn opts)
          fire! (:fire! opts)
          judge! (fn [ctx]
                   (let [pre (when fire! (fire! :judge :pre ctx))
                         met (boolean (goal ctx))
                         _ (when fire! (fire! :judge :post ctx))]
                     {:met met :blocked? (:blocked? pre) :vetoes (:vetoes pre)}))]
      (fn [ctx]
        (if-not goal
          (handler ctx)
          (let [j (judge! ctx)]
            (cond
              (:blocked? j)
              {:done {:error :guardrail-blocked :cell :judge :vetoes (:vetoes j)}}

              (:met j)
              {:done {:result :goal-met :goal-met true :goal-judged true}}

              :else
              (let [a (handler ctx)]
                (if (and (map? a) (contains? a :done) (map? (:done a)))
                  (update a :done merge {:goal-met false :goal-judged true})
                  a)))))))))

;; -- wrap-guardrails ----------------------------------------------------------

(defn previous-cell
  "The cell that just completed before this step: :invoke when the last
  transcript entry is a tool result, :step otherwise (turns>0). nil at orient."
  [ctx]
  (when (pos? (or (:turns ctx) 0))
    (if (= :tool-result (:role (peek (:transcript ctx))))
      :invoke
      :step)))

(defn current-cell
  "The cell this step is about to do: :orient on the first step, else :step."
  [ctx]
  (if (zero? (or (:turns ctx) 0)) :orient :step))

(defn command-verdict
  "A command hook's run result -> verdict: timeout -> :timeout, exit 0 ->
  :pass, anything else -> :fail."
  [rr]
  (cond (:timeout? rr) :timeout
        (zero? (:exit rr)) :pass
        :else :fail))

(defn predicate-verdict
  "A predicate hook's return value -> {:verdict v :reason s}. nil/false ->
  :fail; true or any truthy non-map -> :pass; a map {:verdict v :reason s}
  with v in #{:pass :fail :nudge :block} -> that verdict. An unknown verdict
  is recorded honestly as :skip, so it can never block."
  [ret]
  (cond
    (map? ret)
    (let [v (keyword (:verdict ret))]
      (if (contains? #{:pass :fail :nudge :block} v)
        {:verdict v :reason (or (:reason ret) (:why ret))}
        {:verdict :skip :reason (str "predicate returned an unknown verdict: " (pr-str ret))}))
    ret {:verdict :pass :reason nil}
    :else {:verdict :fail :reason nil}))

(defn make-fire!
  "Build the per-cell hook engine (the gate lattice, M6).

  opts: :hooks (resolved hooks-vector), :record! (fn run-map -> nil),
  :run-command (fn argv timeout -> {:exit :out :timeout?}), :resolve (fn
  symbol -> predicate fn, for :how {:predicate sym} hooks), :turn-id,
  :task-id. Returns (fn [cell position ctx] -> {:blocked? bool :vetoes [..]
  :nudges [..] :runs [..]}).

  A command hook runs out-of-process; its verdict is pass/fail/timeout from
  the exit. A predicate hook runs in-process via :resolve; its verdict is
  pass/fail/nudge/block from its return value (see predicate-verdict). A hook
  with no runnable :how is recorded honestly as :skip, so it can never block.

  Enforcement: under a blocking gate a fail/timeout/block vetoes the step and
  a nudge re-enters it; under an advisory/fail-open gate every verdict is
  recorded but never changes control flow (advisory vs blocking is the
  operator's per-scope choice)."
  [opts]
  (let [hooks (or (:hooks opts) [])
        record! (or (:record! opts) (fn [_] nil))
        run-command (or (:run-command opts)
                        (fn [_ _] {:exit 1 :out "no run-command seam" :timeout? false}))
        resolve (or (:resolve opts) (fn [_sym] nil))
        turn-id (or (:turn-id opts) "thr_unknown")
        task-id (:task-id opts)]
    (fn [cell position ctx]
      (let [matching (filter (fn [hk]
                               (and (= position (keyword (:position hk)))
                                    (or (= "*" (:cell hk))
                                        (= (name cell) (:cell hk)))))
                             hooks)
            runs (mapv (fn [hk]
                         (let [how (:how hk)
                               cmd (:command how)
                               pred (:predicate how)
                               timeout (or (:timeout-ms how) (:timeout_ms hk) 8000)
                               t0 (System/nanoTime)
                               r (cond
                                   (and (vector? cmd) (seq cmd))
                                   (let [rr (try (run-command cmd timeout)
                                                 (catch Exception e
                                                   {:exit 1 :out (str "hook run threw: " (ex-message e)) :timeout? false}))]
                                     {:verdict (command-verdict rr)
                                      :out (:out rr)
                                      :exit (:exit rr)
                                      :ms (long (/ (- (System/nanoTime) t0) 1000000.0))})

                                   (symbol? pred)
                                   (let [p (resolve pred)]
                                     (if-not (ifn? p)
                                       {:verdict :skip
                                        :out (str "predicate " pred " not resolvable")
                                        :exit nil
                                        :ms (long (/ (- (System/nanoTime) t0) 1000000.0))}
                                       (let [v (try (predicate-verdict (p ctx))
                                                    (catch Exception e
                                                      {:verdict :fail
                                                       :reason (str "predicate threw: " (ex-message e))}))]
                                         {:verdict (:verdict v)
                                          :out (:reason v)
                                          :exit nil
                                          :ms (long (/ (- (System/nanoTime) t0) 1000000.0))})))

                                   :else
                                   {:verdict :skip
                                    :out (str "hook " (:id hk) " (" (:kind hk) ") is not runnable (want :command or :predicate)")
                                    :exit nil
                                    :ms 0})
                               run-map {:hook-id (:id hk)
                                        :task-id task-id
                                        :turn-id turn-id
                                        :cell (name cell)
                                        :position (name position)
                                        :verdict (:verdict r)
                                        :exit-code (:exit r)
                                        :output-sha (sha-hex (str (:out r)))
                                        :output-ms (:ms r)}]
                           (record! run-map)
                           {:hook hk :run r :run-map run-map}))
                       matching)
            vetoes (mapv (fn [r]
                           (merge (select-keys (:hook r) [:id :kind :gate :why :cell :position])
                                  {:verdict (get-in r [:run :verdict])
                                   :reason (:out (:run r))}))
                         (filter (fn [r]
                                   (and (= "blocking" (:gate (:hook r)))
                                        (contains? #{:fail :timeout :block}
                                                   (get-in r [:run :verdict]))))
                                 runs))
            nudges (mapv (fn [r]
                           (merge (select-keys (:hook r) [:id :kind :gate :why :cell :position])
                                  {:verdict :nudge
                                   :reason (:out (:run r))}))
                         (filter (fn [r]
                                   (and (= "blocking" (:gate (:hook r)))
                                        (= :nudge (get-in r [:run :verdict]))))
                                 runs))]
        {:blocked? (boolean (seq vetoes))
         :vetoes vetoes
         :nudges nudges
         :runs runs}))))

(defn wrap-guardrails
  "Run the scope's per-cell pre/post hooks around each cell of the step.
  opts: :fire! (fn [cell position ctx] -> {:blocked? :vetoes :nudges}).
  Outermost wrapper, so orient/step pre fire before the inner chain and
  invoke/finalize post fire after it. A blocking hook that fails vetoes the
  step with an honest error done naming the vetoes; a blocking nudge at a
  pre position re-enters the loop as a {:nudge {:reason ..}} action instead
  of returning the step's action (todo/open-issues M6)."
  [opts]
  (fn [handler]
    (let [fire! (:fire! opts)]
      (if-not fire!
        handler
        (fn [ctx]
          ;; post for the cell that just completed (a tool result landed)
          (when (= :invoke (previous-cell ctx))
            (fire! :invoke :post ctx))
          (let [curr (current-cell ctx)
                pre (fire! curr :pre ctx)]
            (cond
              (:blocked? pre)
              {:done {:error :guardrail-blocked :cell curr :vetoes (:vetoes pre)}}

              (seq (:nudges pre))
              {:nudge {:reason (str/join " " (keep :reason (:nudges pre)))
                       :nudges (:nudges pre)}}

              :else
              (let [a (handler ctx)
                    _ (fire! curr :post ctx)
                    cell (cond (contains? a :done) :finalize
                               (contains? a :tool-call) :invoke
                               (contains? a :tool-calls) :invoke
                               :else :step)
                    pre2 (fire! cell :pre ctx)]
                (cond
                  (:blocked? pre2)
                  {:done {:error :guardrail-blocked :cell cell :vetoes (:vetoes pre2)}}

                  (seq (:nudges pre2))
                  {:nudge {:reason (str/join " " (keep :reason (:nudges pre2)))
                           :nudges (:nudges pre2)}}

                  :else
                  (do (when (= :finalize cell) (fire! cell :post ctx))
                      a))))))))))

;; -- wrap-taskboard (compile-time) ---------------------------------------------

(defn resolve-task
  "Resolve a task into loop-as-data via :task-start-fn (fn [task-id] ->
  faraday.harness/task-start). Returns {:manifest effective-manifest :hooks
  hooks-vector :task task-id :title title}. The task's own :manifest wins over
  the project :default-manifest (an EDN string)."
  [opts]
  (let [f (:task-start-fn opts)
        tid (:task-id opts)]
    (when-not (and f tid)
      (fail! "resolve-task requires :task-start-fn and :task-id" opts))
    (let [ts (f tid)
          m (or (:manifest ts)
                (when-let [ds (:default-manifest ts)]
                  (try (edn/read-string ds) (catch Exception _ nil))))]
      {:manifest m
       :hooks (:hooks-vector ts)
       :task tid
       :title (:title ts)})))

;; -- the chain ----------------------------------------------------------------

(def default-stack
  "The stack order, applied innermost-first: history, compress, memory,
  router, repair, permission, goal, guardrails (outermost)."
  [wrap-history wrap-compress wrap-memory wrap-router wrap-repair wrap-permission
   wrap-goal wrap-guardrails])

(defn compile-step-fn
  "Compile a manifest + deps into the middleware-wrapped step-fn for run!/yield.

  deps: {:memory faraday-memory, :goal-fn predicate, :model-agent model-agent
         opts, :hooks resolved hooks-vector, :record-hook-run! fn, :run-command
         fn, :resolve (fn symbol -> predicate fn), :turn-id s, :task-id s,
         :decide fn, :rules [...]}
  opts: :stack (default default-stack), :window, :task-start-fn, :task-id.

  When :task-start-fn + :task-id are given, resolve-task supplies the manifest
  and hooks (wrap-taskboard), splicing the task's manifest over the project
  default. Returns (fn [ctx] action).

  :base-step-fn (in opts or deps) overrides the manifest's :agent realization:
  it is the innermost handler the wrappers wrap, so a caller with its own
  model step (the chat's native-tool-call step) can still compile the same
  history/compress/memory/goal/guardrails spine around it."
  [manifest deps & {:as opts}]
  (let [resolved (when (and (:task-id opts) (:task-start-fn opts))
                   (resolve-task opts))
        m (or (:manifest resolved) manifest)
        hooks (or (:hooks resolved) (:hooks deps))
        fire! (when (seq hooks)
                (make-fire! {:hooks hooks
                             :record! (or (:record! deps) (:record-hook-run! deps))
                             :run-command (:run-command deps)
                             :resolve (:resolve deps)
                             :turn-id (:turn-id deps)
                             :task-id (:task-id deps)}))
        model-agent (merge (:model-agent deps) (:model (:agent m)))
        budget (or (get-in m [:budget]) (:budget deps) (:budget opts))
        cfg (or (:cfg deps) (:cfg opts))
        wrap-opts (merge deps opts {:fire! fire! :hooks hooks
                                    :model-agent (when (seq model-agent) model-agent)
                                    :budget budget
                                    :cfg cfg})
        base (or (:base-step-fn opts) (:base-step-fn deps) (base-step-fn m deps))
        step (reduce (fn [h w] ((w wrap-opts) h)) base (or (:stack opts) default-stack))]
    step))
