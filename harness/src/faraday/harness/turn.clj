;; faraday.harness.turn - the model-chat turn loop, generic over :call/:exec.
;; Pulled out of faraday.harness.chat (Edit 4 chat half, de-composition): the
;; chat TUI and chat-session stay in chat.clj and drive this loop through the
;; :call (model) and :exec (tool) seams plus four dynamic vars - *interrupt*
;; (stop at the next boundary), *on-delta* (streamed thinking), *on-eval*
;; (live tool stdout) and *on-event* (the StreamEvent* narrow waist every
;; client folds). Everything here is pure over its seams: no widgets, no
;; host shell, no board. run-turn! is the third execution strategy over the
;; shared faraday.agent.turn/interpret (blocking run!, parked yield, chat
;; run-turn!): the step-fn's action is interpreted by the shared decision, and
;; this loop realizes the transition with its own seams (native tool_calls,
;; multi-tool batch, repair re-emit, budget/stall/error nudges) while
;; build-messages/parse-action still pin the transcript seam.
(ns faraday.harness.turn
  (:require [clojure.string :as str]
            [faraday.agent.mw :as mw]
            [faraday.agent.failure :as failure]
            [faraday.agent.turn :as turn]
            [faraday.harness.guard :as guard]
            [faraday.harness.convergence :as cg]
            [faraday.harness.llm :as llm]
            [faraday.harness.stream :as stream]
            [faraday.harness.tools :as tools]
            [faraday.harness.image :as image]
            [faraday.policy :as policy]))

;; -- dynamic seams ------------------------------------------------------------
(def ^:dynamic *interrupt*
  "Bound by chat-session around run-turn! on the worker thread; tool executors
  poll it to stop a running command mid-flight." nil)

(def ^:dynamic *on-eval*
  "Bound by chat-session around run-turn!; the tool executors call it with
  each line of live stdout, and with nil to clear the live eval entry once
  the tool result lands." nil)

;; Bound by chat-session around run-turn!; model-step calls it with the running
;; {:reasoning .. :content ..} on each streamed delta, and with nil to clear both
;; live regions before a retry or an escalation starts over.
(def ^:dynamic *on-delta* nil)

(def ^:dynamic *fault-debug?*
  "True (FARADAY_DEBUG) when a turn fault should ALSO print its message, crash
  image path and stack trace to raw stderr. Off by default: raw stderr writes
  garble a glimmer-tui-owned terminal (the fault itself surfaces as the TUI
  :error line and the crash image)."
  (boolean (System/getenv "FARADAY_DEBUG")))

(defn print-fault!
  "Raw-stderr fault report — gated by *fault-debug?* (FARADAY_DEBUG). Writes
  nothing unless the flag is bound true; the default fault path therefore
  writes nothing to stderr."
  [msg crash-path ^Throwable ex]
  (when *fault-debug?*
    (binding [*out* *err*]
      (println "TURN FAULT:" msg)
      (when crash-path
        (println "  crash image:" crash-path)
        (println "  reopen it: jolt repl -> (require '[jolt.image :as i]) (def c (i/read-image " (pr-str crash-path) "))"))
      (when ex (.printStackTrace ex)))))

(def ^:dynamic *on-event*
  "Bound by chat-session around run-turn!; called with each emitted item - a
  stream-event (the live turn) or a transcript-entry (the persistent record).
  When unbound, run-turn! folds items into its own `state` ratom (the headless
  default consumer)." nil)

(defn emit!
  "Deliver one emitted item to the client bound as *on-event*, or fold it into
  `state` when no client is bound (the headless default)."
  [state item]
  (if *on-event*
    (*on-event* item)
    (swap! state stream/fold item)))

(defn format-tool-result
  "One line describing a finished tool run, then its output. Used both for the
  model's next turn and for the transcript."
  [e]
  (str "tool " (:name e) " finished with status " (name (or (:status e) :?))
       (when (some? (:exit e)) (str ", exit " (:exit e)))
       (when (seq (:error e)) (str ", error: " (:error e)))
       ":\n" (or (:text e) "")))

(defn tool-result-text
  "Combine a tool run's stdout and stderr into one text block, stderr labeled,
  so a failed run_shell surfaces its real error. The old (or stdout stderr)
  hid stderr whenever stdout was non-empty."
  [stdout stderr]
  (str (when (seq stdout) stdout)
       (when (seq stderr) (str (when (seq stdout) "\n") "[stderr]\n" stderr))))

(defn- fold-summary
  "A deterministic one-line summary of the folded entries: counts, errors, and
  the last task, so the model keeps enough context without the raw transcript."
  [es]
  (let [roles (frequencies (map :role es))
        errors (seq (keep :error es))
        first-user (first (filter #(= :user (:role %)) es))]
    (str "(so far: " (count es) " entries, "
         (or (:tool-call roles) 0) " tool calls, "
         (or (:tool-result roles) 0) " tool results"
         (when errors (str ", " (count errors) " errors"))
         (when first-user
           (str "; original task: " (subs (str (or (:content first-user) (:text first-user))) 0 (min 80 (count (str (or (:content first-user) (:text first-user))))))))
         ")")))

(defn build-messages
  "Turn conversation entries into OpenAI chat messages. Entries use the chat's
  own roles (:user :assistant :tool-call :tool-result); a tool-call becomes an
  assistant turn carrying the EDN the model emitted, and a tool-result becomes
  a user turn describing what the tool did. opts: :context-budget (default 40) caps
  the transcript entries sent; older ones fold into one summary line so a long
  conversation stays inside the model's window and the prefix stays cache-friendly."
  [system entries & {:keys [context-budget] :or {context-budget 40}}]
  (let [n (count entries)
        entries (if (> n context-budget)
                  (let [dropped (- n context-budget)]
                    (into [{:role :user :content (fold-summary (take dropped entries))}]
                          (drop dropped entries)))
                  entries)]
    (into [{:role "system" :content system}]
          (mapcat
           (fn [e]
             (case (:role e)
               :user [{:role "user" :content (or (:content e) (:text e))}]
               :assistant [{:role "assistant" :content (or (:content e) (:text e))}]
               :tool-call [{:role "assistant"
                            :content (pr-str {:tool-call {:name (:name e) :args (:args e)}})}]
               :tool-result [{:role "user" :content (format-tool-result e)}]
               ;; a wrap-compress fold lands as one :compressed entry carrying
               ;; the summary (a string from :summarize, or the deterministic
               ;; {:count n :kinds {..}} fallback); render it as a user turn.
               :compressed [{:role "user" :content (let [c (:content e)]
                                                      (if (string? c) c (pr-str c)))}]
               [{:role "user" :content (str (or (:content e) (:text e)))}]))
           entries))))

(defn parse-action
  "The EDN action a model content string carries, or nil when it is plain text."
  [content]
  (try
    (let [a (llm/content->action content)]
      (when (map? a) a))
    (catch Exception _ nil)))

(defn tool-call-attempt?
  "True when a model reply that failed to parse as an action still looks like
  it was trying to call a tool (a tool-call keyword, invoke/parameter markup, or
  a bare known-tool-name key), so the turn can feed it back for repair instead
  of silently treating it as the final answer."
  [content]
  (boolean
   (and (string? content)
        (re-find #"(?i):tool[-_]calls?|<\s*/?\s*(?:｜DSML｜\s*)?(?:invoke|parameter)\b|｜DSML｜|\{\s*:(?:run_|read_file|edit_file|write_file|list_tools|board|task_|scope_|hook_|cell|loop_|pool_|vm_)|\x22(?:tool[-_]calls?|tool)\x22\s*:"
                 (str content)))))

(defn- normalize-chat-action
  "Normalize the chat model step's reply into the spine's action vocabulary.
  `call` returns a canonical action map ({:tool-call ..} {:tool-calls [..]}
  {:done ..}) or a plain-text string; the base handler turns the string into
  {:done text} (an answer), {:repair {:raw text}} (a reply that looked like a
  tool call but did not parse), or {:fault msg} (empty/transport)."
  [resp]
  (cond
    (map? resp) resp
    (string? resp)
    (let [a (parse-action resp)]
      (cond
        a a
        (tool-call-attempt? resp) {:repair {:raw resp}}
        (str/blank? resp) {:fault "model returned an empty response"}
        :else {:done resp}))
    :else {:fault (str "model step returned a non-string, non-map reply: " (pr-str resp))}))

(defn- compile-chat-step-fn
  "Compile the mw spine for run-turn!: the chat's own model step (build
  messages, call the :call seam, normalize) is the base handler; wrap-compress
  folds the transcript against the token window when :cfg resolves one (the
  entry-count fold in build-messages remains the no-cfg fallback), wrap-memory
  indexes the thread (FTS5) and injects :salient/:breadcrumbs into the ctx, and
  wrap-goal supplies the goal judge (task-done-goal). run-turn! keeps its
  streaming seams, multi-tool batch, per-tool guard/memo and budget/stall
  nudges. wrap-guardrails is intentionally NOT in this stack: the chat has no
  per-cell hooks vector, and its guard/classify is per-tool-call (run-one), a
  finer granularity than the per-cell fire! engine. Returns (fn [ctx] action)."
  [{:keys [call system goal-fn context-budget cfg memory hooks summarize on-compress! policy]}]
  (let [base (fn [ctx]
               (let [msgs (build-messages system (:transcript ctx)
                                          :context-budget (* 3 (or context-budget 40)))]
                 (normalize-chat-action (call msgs))))]
    (mw/compile-step-fn
     {:v 2 :loop-id "chat-turn" :name "chat-turn"
      :agent {:kind "model"} :max-turns 96
      :budget {:window "learned"}}
     {:goal-fn goal-fn :cfg cfg :memory memory :hooks hooks :summarize summarize
      :on-compress! on-compress! :policy policy}
     :base-step-fn base
     :stack [mw/wrap-compress mw/wrap-memory mw/wrap-goal])))

(defn- truncate-tool-out
  "Cap a tool's output so a whole-file dump cannot flood the model's context.
  Keeps the head and tail and drops the middle, with a marker steering the
  model to outline (the form map), read_file {:start :end} (a range), or grep
  (a symbol) instead of re-dumping. The truncate decision is a faraday.policy
  hook (:output/should-truncate) so a verified policy (P3) can shape outputs;
  the truncation mechanism stays here."
  [s & {:keys [policy]}]
  (let [p (policy/resolve-policy policy)
        s (str s)
        lines (str/split-lines s)
        max-lines (or (:output/max-lines p) 80)
        max-chars (or (:output/max-chars p) 10000)]
    (if ((:output/should-truncate p)
         {:line-count (count lines) :char-count (count s)}
         max-lines max-chars)
      (cond
        (> (count lines) max-lines)
        (let [head (quot max-lines 2)
              tail (- max-lines head 1)]
          (str (str/join "\n" (take head lines))
               "\n… [" (- (count lines) head tail) " lines in the middle omitted — use outline for the form map, read_file {:start :end} for a range, or grep for a symbol]"
               "\n" (str/join "\n" (take-last tail lines))))
        :else
        (str (subs s 0 max-chars)
             "\n… [truncated — use outline / read_file / grep for the part you need]"))
      s)))

(defn done->text
  "The answer text of a :done value: a string passes through; a map yields its
  text field (:done/:text/:answer/:content, recursing once), a vector its
  joined strings. Never pr-str: printing the structure escapes newlines and
  quotes, and the TUI's markdown render then sees one flat line with no
  formatting left to style."
  [d]
  (cond
    (string? d) d
    (map? d) (or (done->text (first (keep (fn [k] (when-let [v (get d k)]
                                                    (when (string? v) v))
                                             [:done :text :answer :content]))))
                 (pr-str d))
    (vector? d) (str/join "\n" (keep (fn [x] (when (string? x) x)) d))
    :else (pr-str d)))

(defn- force-final-answer!
  "The turn budget ran out or the agent stalled: make one more model call that is
  forbidden to use tools, and record its answer. The transcript never ends on a
  bare 'max tool turns' error — the operator always gets the best answer that
  could still be produced."
  [call system es state reason]
  (let [msgs (conj (build-messages system es)
                   {:role "user"
                    :content (str reason
                                  " Give your best final answer now, as exactly one EDN map "
                                  "{:done \"...\"} or plain text; do not call tools.")})
        resp (try (call msgs) (catch Exception _ nil))
        action (if (string? resp) (parse-action resp) resp)
        text (or (cg/force-final-text action resp)
                 ;; no usable answer — the model disobeyed (called a tool) or went
                 ;; silent. Retry once with a harder instruction before falling back.
                 (let [retry-msgs (conj (build-messages system es)
                                        {:role "user"
                                         :content (str reason " You tried to call a tool instead of answering. Reply with PLAIN TEXT or {:done \"...\"} ONLY - no tool calls. What did you find, and what is the next concrete step?")})
                       resp2 (try (call retry-msgs) (catch Exception _ nil))
                       action2 (if (string? resp2) (parse-action resp2) resp2)]
                   (or (cg/force-final-text action2 resp2)
                       (cg/disobedience-note action))))]
    (emit! state (stream/completion text))
    (swap! state assoc :busy? false :error nil)
    text))

(defn- task-focus
  "The active task topic for the 7-section summary prompt: the first user turn's
  content, clipped to a summary-appropriate length."
  [es]
  (let [first-user (first (keep (fn [e]
                                  (when (= :user (:role e))
                                    (or (:content e) (:text e))))
                                es))]
    (when (seq (str first-user))
      (subs (str first-user) 0 (min 200 (count (str first-user)))))))

(defn- compact-and-continue!
  "The turn's tool budget ran out but it is not stalled: fold the transcript to
  head ⊕ summary ⊕ tail (the same fold wrap-compress does), then append a
  reflection checkpoint so the model resumes from the summary toward the goal
  instead of the loop force-stopping with 'ran out of tool turns'. Returns the
  new entry vector (folded + checkpoint)."
  [{:keys [summarize on-compress! policy]} es reason]
  (when on-compress! (on-compress! {:transcript (vec es)}))
  (let [folded (mw/compress-entries (vec es)
                                    :summarize summarize
                                    :task (task-focus es)
                                    :policy policy)
        checkpoint {:role :user
                    :content (str reason
                                  " I have folded the transcript so far into the summary above "
                                  "(full detail is still re-openable via session_recall {:ref \"#N\"}). "
                                  "Reflect on what is done and what remains, then continue: take the next "
                                  "concrete action now and keep going until the goal is actually finished.")}]
    (conj folded checkpoint)))

(defn egress-hint
  "Pure mapping from an exec result to the HITL request the agent should surface
  when sandbox egress is denied: a data-access request to the operator instead
  of a bare retryable error (the model would otherwise thrash). Returns nil for
  a non-egress result, so it is spec-able in isolation."
  [res]
  (when (= :egress-denied (:kind res))
    {:hitl-request {:kind :egress :domain (:domain res) :port (:port res)}
     :error (str "egress denied — outbound to "
                 (:domain res) ":" (or (:port res) 443)
                 " is blocked by the sandbox. Surface this to the operator and "
                 "ask them to run /allow " (:domain res) ":" (or (:port res) 443)
                 " (or deny it) rather than retrying.")}))

(defn run-batch
  "Run (f item) for each item concurrently (jolt future snapshots the dynamic
  bindings), returning the per-item entry seqs flattened in item order. This is
  the fan-out behind the chat's multi-tool batch: execution overlaps, the
  transcript stays ordered. A submission the agent gate rejects - the process is
  exiting and shutdown-agents has closed the pool, the quit race that used to
  fault the turn with a RejectedExecutionException - comes back as an
  interrupted tool result, so the turn stops cleanly instead of crashing.
  SUBMIT is the submission seam (default: jolt future); the spec drives the
  rejection without closing the real pool."
  ([f items] (run-batch f items (fn [f it] (future (f it)))))
  ([f items submit]
   (let [submits (mapv (fn [it]
                         (try (submit f it)
                              (catch java.util.concurrent.RejectedExecutionException e
                                e)))
                       items)]
     (vec (mapcat (fn [s]
                    (if (instance? java.util.concurrent.RejectedExecutionException s)
                      [{:role :tool-result :name "batch" :status :error
                        :error (str "turn stopped - process exiting: " (ex-message s))
                        :interrupted? true}]
                      (deref s)))
                  submits)))))

(defn- convergence-trace!
  "When FARADAY_TURN_TRACE is set, append this iteration's convergence state to
  /tmp/faraday-turn-trace.log. The loop's runtime decisions — stall, progressed?,
  the turn budget, the last tool — held as observable data, so a thrash or a
  force-final is debugged by reading the trace instead of reconstructing the
  stall counter from the transcript. This is the loop-as-data observability the
  manifest (loop.clj) lacks for the runtime." 
  [left stall reported repairs compactions progressed? es]
  (when (System/getenv "FARADAY_TURN_TRACE")
    (let [last-tool (->> es reverse (some (fn [e] (when (= :tool-call (:role e)) (:name e)))))]
      (spit "/tmp/faraday-turn-trace.log"
            (format "left=%s stall=%s reported=%s repairs=%s compactions=%s progressed=%s entries=%s last-tool=%s%n"
                    left stall reported repairs compactions progressed? (count es) last-tool)
            :append true))))

(defn run-turn!
  "Drive one agentic turn: loop model call -> tool exec until the model answers.
  opts: :call (fn messages -> content), :exec (fn name args -> result), :system,
  :max-turns, :max-stall (consecutive no-progress tool steps before stopping).
  Appends entries to `state` and clears :busy?; on a fault or stall sets :error.
  Safe to run on a worker thread (only ratom swaps, no widget touches)."
  [opts state entries]
  (let [{:keys [call exec system max-turns max-stall max-repairs max-compactions goal-fn context-budget guard cfg memory hooks summarize on-compress! thread-id crash-dir rescue-call rescue-turns rescue-depth read-nudge-cap]} opts
        ;; the execution policy (faraday.policy): resolved once here, so the
        ;; output/stop hooks and wrap-compress share one effective policy
        policy* (policy/resolve-policy (:policy opts))
        ;; :system may be a 0-arity fn so standing cells/loop rules are re-read
        ;; each user turn (they ride every request); normalize to a string here.
        system (if (ifn? system) (system) system)
        ;; :cfg may likewise be a 0-arity fn (the chat's settings ratom), so a
        ;; mid-session settings change takes effect on the next turn; normalize
        ;; once per turn (the compiled spine is rebuilt each run-turn!). A map
        ;; (a plain resolved cfg) is already a value, and maps are IFn, so fn?
        ;; — not ifn? — is the discriminator.
        cfg (if (fn? cfg) (cfg) cfg)
        interrupt (or *interrupt* (:interrupt opts) (atom false))
        max-stall (or max-stall 3)
        max-repairs (or max-repairs 3)
        ;; convergence guards (faraday.harness.convergence): the read-cap forces
        ;; convergence on a pure-read marathon regardless of progress; the dedup
        ;; cap escalates a cached repeat the model keeps re-issuing.
        read-cap (or (:read-cap opts) cg/default-read-cap)
        error-refusal-cap (or (:error-refusal-cap opts) cg/default-error-refusal-cap)
        read-nudge-cap (or (:read-nudge-cap opts) cg/default-read-nudge)
        dedup-cap (or (:dedup-cap opts) cg/default-dedup-cap)
        rescue-turns (or rescue-turns cg/default-rescue-turns)
        rescue-depth (or rescue-depth 0)
        max-compactions (or max-compactions 3)
        context-budget (or context-budget 40)
        step-fn (compile-chat-step-fn {:call call :system system
                                       :goal-fn goal-fn
                                       :context-budget context-budget
                                       :cfg cfg :memory memory :hooks hooks :summarize summarize
                                       :on-compress! on-compress!
                                       :policy policy*})
        seen (atom {})
        fuzzy-memo (atom {})
        error-counts (atom {})
        mutates? (fn [name args]
                   (if (contains? #{"run_shell" "shell" "exec"} name)
                     (guard/mutating-shell? (:argv args))
                     (not (tools/read-only-tools name))))
        run-one (fn [name args es]
                  (let [key [name args]
                        prior (get @seen key)
                        mk-call (fn [] {:role :tool-call :name name :args args})
                        mk-result (fn [res]
                                    (merge
                                     {:role :tool-result :name name
                                      :status (:status res)
                                      :exit (:exit res)
                                      :text (truncate-tool-out (tool-result-text (:stdout res) (:stderr res)) :policy policy*)
                                      :error (:error res)
                                      :fatal? (true? (:fatal? res))
                                      :interrupted? (true? (:interrupted? res))
                                      :progress? (if (contains? res :progress?)
                                                   (:progress? res)
                                                   (and (= :ok (:status res))
                                                        (mutates? name args)))}
                                     ;; surface a data-access request to the operator instead of
                                     ;; letting the model thrash: the TUI can render this as an
                                     ;; add/deny prompt, and the agent sees a clear next step.
                                     (egress-hint res)))
                        live-call! (fn []
                                     (emit! state (stream/tool-call-event name args)))
                        live-entry! (fn [re]
                                      (emit! state re)
                                      (when *on-eval* (*on-eval* nil))
                                      re)]
                    (live-call!)
                    (let [fkey (cg/fuzzy-read-key name args)
                          fprior (when fkey (get @fuzzy-memo fkey))]
                      (if (and (not prior) fprior (tools/read-only-tools name))
                        [(mk-call)
                         (live-entry! (assoc (:result fprior)
                                             :text "(same file already read this turn — result unchanged; act on it, don't re-read)"
                                             :cached? true))]
                        (if prior
                      ;; exact repeat of a call already made this turn: replay the
                      ;; prior outcome instead of re-running. A read-only re-read
                      ;; returns a short "unchanged" note; a failed call is refused
                      ;; with its earlier error rather than re-failing. This turns
                      ;; the loop away from thrash/re-failure and toward acting.
                      (if (:ok prior)
                        (let [reps (inc (:repeats prior 0))]
                          (swap! seen assoc key (assoc prior :repeats reps))
                          (if (= :refuse (cg/dedup-decision reps dedup-cap))
                            ;; escalated past the dedup cap: the model ignored the
                            ;; 'act on it' note this many times — refuse instead of
                            ;; replay, so this no-progress refusal climbs the read-cap
                            ;; to convergence instead of being waved off again.
                            [(mk-call)
                             (live-entry! (mk-result {:status :error
                                                      :error (cg/dedup-note reps name)}))]
                            [(mk-call)
                             (live-entry! (assoc (:result prior)
                                                 :text "(repeat this turn — result unchanged from your earlier identical call; act on it, don't re-read)"
                                                 :cached? true))]))
                        [(mk-call)
                         (live-entry! (mk-result {:status :error
                                                  :error (str "you already tried this exact call this turn and it errored: "
                                                              (:error prior)
                                                              ". Do not repeat it — fix the args/path or inspect what exists first.")}))])
                      ;; fresh call: guard, exec, record. Remember the outcome so a
                      ;; repeat short-circuits; a successful non-read-only tool may
                      ;; have changed state, so it drops the memo.
                      (let [ecount (get @error-counts name 0)
                            refusal (or (when (= :refuse (cg/error-refusal-decision ecount error-refusal-cap))
                                          (cg/error-refusal-note name ecount))
                                        (and guard (guard {:name name :args args} es)))
                            res1 (if refusal {:status :error :error refusal} (exec name args))
                            [res-final call1 re1 call2 re2]
                            (if (and (true? (:retryable? res1)) (not (:interrupted? res1)))
                              ;; the sandbox recycled itself; replay once on the fresh
                              ;; VM and record both attempts so the trace shows the
                              ;; recycle + retry instead of a bare error
                              (let [re1 (live-entry! (mk-result res1))
                                    _ (live-call!)
                                    res2 (exec name args)
                                    re2 (live-entry! (mk-result res2))]
                                [res2 (mk-call) re1 (mk-call) re2])
                              [res1 (mk-call) (live-entry! (mk-result res1)) nil nil])]
                        (cond
                          (= :ok (:status res-final))
                          (do (swap! error-counts dissoc name)
                          (if (tools/read-only-tools name)
                            (do (swap! seen assoc key {:ok true :result (or re2 re1)})
                                (when-let [fk (cg/fuzzy-read-key name args)]
                                  (swap! fuzzy-memo assoc fk (or re2 re1))))
                            (when (mutates? name args)
                              (reset! seen {})
                              (reset! fuzzy-memo {}))))
                          (= :error (:status res-final))
                          (do (swap! seen assoc key {:ok false :error (:error res-final)})
                              (swap! error-counts update name (fnil inc 0))))
                        (if re2
                          [call1 re1 call2 re2]
                          [call1 re1])))))))
        budget-note (fn [left]
                       (cond
                         (<= left 2)
                         "Only 2 tool turns left: do not read any more files — make the edit (or give the answer) now with what you already have."
                         (<= left 4)
                         "A few tool turns left: start editing now; only read a file if one targeted read unblocks the edit."
                         :else nil))
        error-note (fn [es]
                     (let [streak (failure/failure-streak es)]
                       (when (failure/should-reflect? streak failure/failure-threshold)
                         (failure/reflection-nudge streak))))
        stall-note (fn [es stall progressed?]
                     (when (and progressed?
                                (>= stall (dec max-stall))
                                (< stall max-stall))
                       "You already made progress this turn, then kept reading without changing anything further — act now: finish the edit, mark the stale tasks done (task_set_status <id> done), or run the verification you have been preparing. Do not re-read anything you have already seen; if you are truly blocked, say so in your final answer."))
        progress-report? (fn [text]
                           (boolean
                            (and (string? text)
                                 (re-find #"(?i)(not finished|unfinished|not done|not yet|remaining|progress made|still need|to do:)" (str text)))))
        terminal-answer! (fn [es text]
                           (let [answer {:role :assistant :content text}]
                             (emit! state (stream/completion text))
                             (if (progress-report? text)
                               {:cont (conj es
                                            answer
                                            {:role :user
                                             :content "That is a status report, not a finished answer. Keep working: make the edits you listed now, verify them, and only stop when they are actually done — do not re-read files you have already read."})
                                :reported? true}
                               :done)))
        step! (fn [es left stall progressed?]
                (let [ctx {:transcript (cond-> (vec es)
                                         (budget-note left)
                                         (conj {:role :user :content (budget-note left)})
                                         (stall-note es stall progressed?)
                                         (conj {:role :user :content (stall-note es stall progressed?)})
                                         (error-note es)
                                         (conj {:role :user :content (error-note es)}))
                           :entries es
                           :thread-id thread-id}
                      action (step-fn ctx)
                      t (turn/interpret (assoc ctx :max-turns Long/MAX_VALUE :turns 0
                                               :nudges 0 :max-nudges 8)
                                        action)]
                  (cond
                    ;; the operator interrupted the turn while the model was
                    ;; thinking: stop now instead of acting on a partial reply
                    (and interrupt @interrupt)
                    {:cont es :interrupted true}

                    ;; the goal judge (wrap-goal) ruled the goal met before the
                    ;; step; the chat still asks the model for a final answer
                    (get-in action [:done :goal-met])
                    {:goal-met true :es es}

                    ;; one tool call (EDN/DSML or a single native tool_call)
                    (= :tool-call (:t t))
                    (let [tc (:call t)
                          entries (vec (run-one (:name tc) (:args tc) es))
                          fatal (some (fn [e] (when (:fatal? e) (or (:error e) "fatal tool error"))) entries)
                          interrupted (boolean (some :interrupted? entries))]
                      {:cont (into es entries)
                       :progress? (boolean (some :progress? entries))
                       :fatal fatal
                       :interrupted interrupted})

                    ;; several tool calls (native multi-tool batch): fan out the
                    ;; independent calls concurrently (jolt future snapshots the
                    ;; dynamic bindings, so *interrupt*/*on-eval* still reach the
                    ;; exec seam), then collect in order so the transcript stays
                    ;; ordered while execution overlaps instead of running serially.
                    (= :tool-calls (:t t))
                    (let [tcs (:calls t)
                          entries (run-batch (fn [tc] (run-one (:name tc) (:args tc) es)) tcs)
                          fatal (some (fn [e] (when (:fatal? e) (or (:error e) "fatal tool error"))) entries)
                          interrupted (boolean (some :interrupted? entries))]
                      {:cont (into es entries)
                       :progress? (boolean (some :progress? entries))
                       :fatal fatal
                       :interrupted interrupted})

                    ;; done: render the answer and stop
                    (= :done (:t t))
                    (let [d (:done t)
                          text (if (string? d) d (pr-str d))]
                      (terminal-answer! es text))

                    ;; a reply that did not parse as a tool call but still
                    ;; looks like one: feed it back so the model repairs its own
                    ;; call instead of the turn silently ending on garbage
                    (= :repair (:t t))
                    (let [resp (:raw t)]
                      {:cont (conj es
                                   {:role :assistant :content (str resp)}
                                   {:role :user
                                    :content (str "That reply did not parse as a tool call. "
                                               "Re-emit it as exactly one valid EDN map: "
                                               "{:tool-call {:name \"...\" :args {...}}} "
                                               "or {:done \"...\"}, with nothing else around it.")})
                       :repair? true})

                    ;; the model returned an empty string (its transport failed
                    ;; three times and the circuit has not opened yet): that is a
                    ;; fault, not an empty answer
                    (= :fault (:t t))
                    {:fault (:fault t)}

                    ;; transitions the chat's reduced stack never produces
                    ;; (nudge/spawn/step-error/invalid/max-turns), but the
                    ;; shared interpreter knows: stop honestly rather than act
                    ;; on an unknown transition
                    :else
                    {:fault (str "turn transition " (:t t) ": " (pr-str t))})))
     ;; converge-end!: what a FAILED convergence guard does - instead of ending
     ;; the turn on a bare force-final it kicks off ONE bounded rescue loop: a
     ;; fresh run-turn! over the failed transcript with the guard's corrective
     ;; brief appended and a small tool budget, escalating to the setup's
     ;; configured deeper thinker (:rescue-call, resolved from the :escalation
     ;; ladder by the caller) when present, guiding the same model otherwise.
     ;; The rescue runs at :rescue-depth 1, where cg/rescue-decision falls
     ;; through to :stop - its own guards then force-final - so this is bounded
     ;; by construction: one rescue, ever.
     converge-end! (fn [es guard diagnosis reason]
                     (if (= :stop (cg/rescue-decision rescue-depth (some? rescue-call)))
                       (force-final-answer! call system es state reason)
                       (let [brief (cg/corrective-brief guard diagnosis)
                             rescue-opts (-> opts
                                             (assoc :max-turns rescue-turns
                                                    :rescue-depth (inc rescue-depth)
                                                    :max-compactions 0)
                                             (cond-> rescue-call (assoc :call rescue-call)))]
                         (run-turn! rescue-opts state
                                    (conj es {:role :user :content brief})))))]
    (loop [left (or max-turns 96)
           stall 0
           reported 0
           repairs 0
           stall-nudges 0
           read-nudges 0
           compactions 0
           progressed? false
           start-count (count entries)
           es entries]
      (convergence-trace! left stall reported repairs compactions progressed? es)
      (cond
        (>= reported 3)
        (converge-end! es :progress-report-thrash reported
          "You have reported progress three times without finishing — do the actual work now, or state plainly what is blocking you.")

        (>= repairs max-repairs)
        (converge-end! es :parse-failure repairs
          "Your tool calls keep failing to parse — stop calling tools and give your best final answer now, as plain text or {:done \"...\"}.")

        ;; read-cap: a marathon of consecutive no-progress calls (the da683852
        ;; read-only thrash) forces convergence REGARDLESS of whether the agent
        ;; ever progressed — the stall branch below is gated on progressed?, so a
        ;; pure-read agent slipped all the way to budget death. Nudges were ignored
        ;; 28x, so this ENFORCES: end the turn with a convergence demand.
        (= :force (cg/converge-decision stall read-cap))
        (converge-end! es :read-marathon stall (cg/converge-note stall))

        ;; early act-now nudge: a pure-read agent (never progressed) is told to
        ;; act at read-nudge, well before the read-cap force, and reminded to
        ;; batch independent reads. Bounded by read-nudge-escapes.
        (and (not progressed?)
             (= :nudge (cg/read-nudge-decision stall read-nudge-cap read-nudges cg/default-read-nudge-escapes)))
        (recur left stall reported repairs stall-nudges (inc read-nudges) compactions progressed? start-count
               (conj es {:role :user :content (cg/read-nudge-note stall)}))

        ;; tool budget exhausted (entry-count OR max-turns) but not stalled:
        ;; fold head ⊕ summary ⊕ tail and continue toward the goal instead of
        ;; force-stopping, so a long-horizon task keeps making progress across
        ;; budget boundaries. Only after several successive no-progress folds
        ;; (a real stall) do we force-final.
        (or (> (- (count es) start-count) (* 3 context-budget))
            (zero? left))
        (if (< compactions max-compactions)
          (let [es' (compact-and-continue! {:summarize summarize
                                            :on-compress! on-compress!
                                            :policy policy*}
                                           es
                                           (if (zero? left)
                                             "You have used every tool turn."
                                             "You've used most of your tool turns."))]
            (recur (or max-turns 96)  ; reset the turn budget for the new window
                   0                  ; reset stall
                   reported           ; keep: repeated progress-reports are a real stall
                   repairs            ; keep: parse failures are not fixed by folding
                   0                  ; reset stall-nudges: a fresh window gets fresh escapes
                   read-nudges          ; keep: spent nudges stay spent
                   (inc compactions)
                   false              ; reset progressed?
                   (count es')        ; new start-count for the folded window
                   es'))
          (converge-end! es :budget-exhausted compactions
            "You have compacted and continued repeatedly without finishing — give your best final answer now, and say plainly if it is unfinished."))

        ;; stall bites only after the turn already made progress: a pure-read
        ;; task is bounded by budget/turns, but a fix task that mutates then
        ;; drifts back into reading is forced to act (dirge's "arm after first
        ;; progress").
        (and progressed? (>= stall max-stall))
        (let [decision (cg/stall-action progressed? stall max-stall
                                        stall-nudges cg/default-stall-escapes)]
          (if (= :force decision)
            (converge-end! es :drift-after-progress stall
              "You already made progress, then kept making calls that changed nothing - stop reading and finish: run the verification, make the last edit, or state plainly what is blocking you.")
            (recur left
                   0                  ; a fresh window to act, not a dead end
                   reported
                   repairs
                   (inc stall-nudges) ; one escape spent
                   read-nudges
                   compactions
                   progressed?
                   start-count
                   (conj es {:role :user
                             :content (cg/stall-nudge-note stall)}))))

        @interrupt
        (do (emit! state (stream/completion "Stopped."))
            (swap! state assoc :busy? false :error nil))

        :else
        (let [outcome (try (step! es left stall progressed?)
                           (catch Exception e
                             {:fault (or (ex-message e) "turn failed") :ex e}))]
          (cond
            (:goal-met outcome)
            (force-final-answer! call system es state
              "The goal is met — give your final answer now.")

            (:fault outcome)
            (let [msg (:fault outcome)
                  ex (:ex outcome)
                  crash-path (image/dump-crash!
                              crash-dir thread-id
                              {:error (when ex (Throwable->map ex))
                               :thread-id thread-id
                               :messages (:messages @state)
                               :entries es
                               :cfg (image/redact-cfg cfg)})]
              (emit! state (stream/completion (str "Turn stopped: " msg)))
              (swap! state assoc :busy? false :error msg)
              ;; the crash image already holds the full Throwable->map and the
              ;; reopen hint; raw stderr writes here garble a glimmer-tui-owned
              ;; terminal (a 402's stack trace printed over the live screen),
              ;; so they are opt-in via FARADAY_DEBUG.
              (when *fault-debug?* (print-fault! msg crash-path ex)))
            (= :done outcome) (swap! state assoc :busy? false)
            (:fatal outcome)
            (let [msg (:fatal outcome)]
              ;; fail fast: the turn ends with a final assistant answer carrying
              ;; the fatal error, not a bare :error with no answer.
              (emit! state (stream/error-event msg))
              (swap! state assoc :busy? false))
            (:cont outcome)
            (if (:interrupted outcome)
              (do (emit! state (stream/completion "Stopped."))
                  (swap! state assoc :busy? false :error nil))
              (recur (dec left)
                     (if (:progress? outcome) 0 (inc stall))
                     (if (:reported? outcome) (inc reported) 0)
                     (if (:repair? outcome) (inc repairs) 0)
                     stall-nudges
                     read-nudges
                     compactions
                     (or progressed? (:progress? outcome))
                     start-count
                     (:cont outcome)))
            :else            (swap! state assoc :busy? false)))))))
