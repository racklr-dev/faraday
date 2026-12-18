;; faraday.harness.app — the agentic chat component faraday.harness.chat wires
;; and faraday.harness.console mounts: one chat-app component fn plus its
;; helpers — the model step + circuit breaker, the working-context builder, the
;; headless chat-session, the undo/redo branch rewind, the transcript scroll
;; pinning, and the command/dialog/settings actions the keymap runs.
;;
;; Rendering + transcript readouts live in faraday.harness.render; the turn
;; loop in faraday.harness.turn; taskboard parsing/rows in
;; faraday.harness.taskboard. This file binds those pieces to the glimmer-tui
;; surface and the session/exec seams.
(ns faraday.harness.app
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [faraday.harness :as h]
            [faraday.harness.bootstrap :as bootstrap]
            [faraday.harness.run :as run]
            [faraday.harness.render :as render]
            [faraday.harness.commands :as cmd]
            [faraday.harness.config :as config]
            [faraday.calculus.budget :as ctx]
            [faraday.harness.dialog :as dialog]
            [faraday.harness.exec :as exec]
            [faraday.harness.guard :as guard]
            [faraday.harness.jev :as jev]
            [faraday.bus :as bus]
            [faraday.harness.llm :as llm]
            [faraday.harness.mouse :as mouse]
            [faraday.harness.session :as session]
            [faraday.harness.composer :as composer]
            [faraday.harness.splash :as splash]
            [faraday.harness.settings :as settings]
            [faraday.harness.status :as status]
            [faraday.harness.prompt :as prompt]
            [faraday.harness.stream :as stream]
            [faraday.harness.terminal :as term]
            [faraday.harness.taskboard :as taskboard]
            [faraday.harness.workflows :as wf]
            [faraday.harness.theme-picker :as theme-picker]
            [faraday.harness.tools :as tools]
            [faraday.harness.turn :as turn]
            [faraday.harness.views :as views]
            [faraday.harness.model :as model]
            [faraday.harness.settings-updates :as settings-updates]
            [faraday.harness.dialog-updates :as dialog-updates]
            [faraday.harness.history-updates :as history-updates]
            [faraday.harness.transcript-effects :as transcript-effects]
            [faraday.harness.turn-guard :as turn-guard]
            [faraday.harness.turn-stream :as turn-stream]
            [faraday.harness.turn-persist :as turn-persist]
            [faraday.harness.cells :as cells]
            [faraday.harness.promote :as promote]
            [faraday.harness.self :as self]
            [faraday.harness.loop :as loop]
            [faraday.harness.worker :as worker]
            [otel.trace :as trace]
            [faraday.harness.image :as image]
            [faraday.themes :as themes]
            [glimmer.core :as ui]
            [glimmer.ratom :as r]
            [glimmer-tui.core :as tui]
            [glimmer-tui.screen :as scr]
            [glimmer-tui.keys :as k]
            [glimmer-tui.widget :as w]
            [glimmer-tui.widgets.scroll :as scroll]
            [jolt.host]))

;; the wrapping composer tag has to be registered before the tree uses it.
(defonce ^:private _composer-installed (do (composer/install!) (splash/install!) true))

;; register the dialog's zero-size :focus-sink widget once, at load
(dialog/install!)

;; The tab bar's accelerators: page -> key, overridable per operator via
;; settings [:chat :tab-keys]. tab-pages is the cycle order for ctrl+arrows.
(def default-tab-keys {:chats "f1" :runs "f2" :sandboxes "f3" :cells "f4"
                       :workflows "f5" :board "f6" :settings "f7" :promote "f8"})
(def tab-pages [:chats :runs :sandboxes :cells :workflows :board :settings :promote])

(defn- cycle-page
  "The page d steps from `v` around the tab cycle (wraps both ways)."
  [v d]
  (nth tab-pages (mod (+ (.indexOf tab-pages v) d) (count tab-pages))))

;; -- colours -----------------------------------------------------------------
;; All colours resolve through faraday.themes/color at paint time; this file
;; carries no hex literals and no theme-file knowledge. The active pack is
;; selected by ~/.faraday/settings.json {"theme": "...", "appearance": "..."}.


;; -- working context ---------------------------------------------------------
;; Injected into the system prompt so the model spends its turn budget on the
;; task instead of rediscovering where it is. setup-chat probes the facts; the
;; builder stays pure so tests can pin it.

(defn last-user-index
  "Index of the last :user entry in `messages`, or nil when there is no user turn."
  [messages]
  (last (keep-indexed (fn [i e] (when (= :user (:role e)) i)) messages)))

(defn undo-turn
  "Split `messages` into [before rewound]: rewound is the last user turn, the
  final :user entry and everything after it. Returns nil when there is no user
  turn to rewind."
  [messages]
  (let [v (vec messages)]
    (when-let [i (last-user-index v)]
      [(subvec v 0 i) (subvec v i)])))

(defn history-undo
  "Rewind the last turn of a history map {:messages [...] :redo [branch ...]}:
  move the last user turn (and everything after it) onto the top of :redo.
  Returns the new history map, or nil when there is nothing to rewind."
  [{:keys [messages] :as history}]
  (when-let [[before rewound] (undo-turn messages)]
    (assoc history
           :messages before
           :redo (conj (vec (:redo history)) rewound))))

(defn history-redo
  "Return to the branch the last rewind left: pop the top of :redo back onto
  :messages. Returns the new history map, or nil when nothing was rewound."
  [{:keys [messages redo] :as history}]
  (when (seq redo)
    (assoc history
           :messages (into (vec messages) (peek redo))
           :redo (pop redo))))

(defn- repair-note []
  "Return a valid action: exactly one of a tool call or {:done \"...\"}.")

(defn- model-step
  "The chat's model step: native function calling (tools -> tool_calls) with a
  repair + escalate fallback. `primary` and `strong` are provider cfgs; returns
  a canonical action map ({:tool-call ..} {:tool-calls [..]} {:done ..}) or a
  plain-text string (never nil). On a null result it retries with repair
  guidance, then escalates to the strong provider. `usage` (a ratom) accumulates
  every billed response's token usage across retries via llm/add-usage."
  [primary strong messages usage]
  (let [on-delta turn/*on-delta*
        interrupt turn/*interrupt*
        last-err (atom nil)
        try-cfg (fn [cfg extra clear?]
                  (let [msgs (if extra (conj messages {:role "user" :content extra}) messages)]
                    (when (and clear? on-delta) (on-delta nil))
                    (try
                      (let [cfg (cond-> (assoc cfg :tools (tools/openai-tools))
                                  on-delta (assoc :stream true))
                            r (llm/completion->result cfg msgs on-delta interrupt)]
                        (swap! usage llm/add-usage (:usage r))
                        (:action r))
                      (catch Exception e
                        (reset! last-err e)
                        nil))))]
    (or (try-cfg primary nil false)
        (when-not (and interrupt @interrupt)
          (try-cfg primary (repair-note) true))
        (when-not (and interrupt @interrupt)
          (try-cfg strong (str (repair-note) " Escalate: reason carefully.") true))
        ;; every retry threw (transport/auth/timeout) — surface the real error
        ;; so the turn reports it instead of a blank "empty response"
        (if-let [e @last-err]
          (throw e)
          ""))))

(defn- with-circuit-breaker
  "Wrap a model `f` so N (default 3) consecutive give-ups (blank strings) open a
  circuit: later calls short-circuit to a :done error instead of re-calling the
  model. A non-blank result resets the failure count."
  [breaker f]
  (fn [x]
    (if (:open? @breaker)
      {:done (str "circuit open: " (:failures @breaker) " consecutive model failures")}
      (let [res (f x)]
        (if (and (string? res) (str/blank? res))
          (let [n (inc (:failures @breaker))]
            (swap! breaker assoc :failures n :open? (>= n 3))
            (if (>= n 3)
              {:done (str "circuit open after " n " model failures — could not answer")}
              res))
          (do (swap! breaker assoc :failures 0)
              res))))))

;; -- the UI -------------------------------------------------------------------

(defn- root-widget
  "The live root widget atom, or nil, from the running glimmer-tui app. The
  transcript scroll lives inside it; this is only for pinning that scroll to the
  bottom and fails closed."
  []
  (:root @@#'glimmer-tui.core/app))

(defn- find-scroll-widget
  [w]
  (when w
    (if (= :scroll (:tag @w))
      w
      (some find-scroll-widget (:children @w)))))

(defn- scroll-to-bottom!
  "Pin the transcript scroll to the bottom. Every caller runs on the loop thread
  (the every! timer, send!, the pending flush), so the mutation is done inline
  rather than scheduled. Setting :y-offset to a huge number is enough:
  arrange-scroll clamps it to the fresh max offset at layout time, so this never
  needs the current layout."
  []
  (when-let [sw (some-> (root-widget) find-scroll-widget)]
    (swap! sw update :state assoc :x-offset 0 :y-offset 2147483647)
    (w/touch!)))

(defn- transcript-scroll!
  "Scroll the transcript viewport by what `ev` implies. The composer entry is
  always focused, so arrow/page keys never reach the :scroll widget (a sibling);
  they bubble here instead and we drive the laid-out scroll node directly.
  Scrolling up, or Home, detaches `follow?` (stop auto-pinning); End, or
  scrolling down to the bottom, re-arms it."
  [ev follow?]
  (let [{:keys [tree root]} @@#'glimmer-tui.core/app]
    (when (and tree root)
      (when-let [n (some (fn [x] (when (= :scroll (w/container-kind (:tag x))) x))
                         (w/walk tree))]
        (when-let [wid (w/find-widget root (:id n))]
          (let [page (max 1 (dec (max 1 (:h (:viewport n) 0))))
                move
                (cond
                  (k/match? ev "up") [:by -1]
                  (k/match? ev "down") [:by 1]
                  (k/match? ev "pgup") [:by (- page)]
                  ;; Home jumps to the top and detaches: the operator wants to
                  ;; read the history
                  (k/match? ev "home") [:to-top]
                  ;; End jumps to the bottom and re-follows
                  (k/match? ev "end") [:to-bottom]
                  ;; PgDn pages while following; detached it jumps back to the
                  ;; bottom and re-follows, instead of paging screen by screen
                  (k/match? ev "pgdn") (if @follow? [:by page] [:to-bottom])
                  :else nil)]
            (when move
              (let [kind (first move)
                    moved? (case kind
                             :by (scroll/scroll-by! wid n 0 (second move))
                             :to-top (scroll/scroll-to! wid n 0 0)
                             :to-bottom (scroll/scroll-to! wid n 0 2147483647))]
                (when (or (= :to-top kind)
                          (and (= :by kind) (neg? (second move))))
                  (reset! follow? false))
                (when (or (= :to-bottom kind)
                          (and (= :by kind) (pos? (second move)) (not moved?)))
                  (reset! follow? true))))))))))

  (defn- live-cols
  "Live terminal columns: the mounted glimmer-tui screen when present (the
  authoritative size for the chat TUI — jolt.host/term-size reports the jolt
  REPL's terminal, not faraday's), else jolt.host/term-size, else nil."
  []
  (or (try (let [[c _] (scr/size (:screen @@#'glimmer-tui.core/app))]
             (when (pos? c) c))
           (catch Throwable _ nil))
      (try (let [[_ c] (jolt.host/term-size)] c)
           (catch Throwable _ nil))))

  (defn- live-rows
  "Live terminal rows, from the same mounted screen live-cols reads."
  []
  (or (try (let [[_ r] (scr/size (:screen @@#'glimmer-tui.core/app))]
             (when (pos? r) r))
           (catch Throwable _ nil))
      (try (let [[_ r] (jolt.host/term-size)] r)
           (catch Throwable _ nil))))

  (defn- wrap-width
  "Columns to wrap transcript text to. Live terminal width wins (minus the
  scrollbar column and a one-column inset); an explicit :wrap (--wrap flag or
  chat.wrap) is used literally; headless falls back to 92. `cols`, when given,
  is the live width the caller already measured."
  [opts & [cols]]
  (let [explicit (:wrap opts)
        live (or cols (live-cols))
        cols (or explicit live 92)]
    (max 24 (- (long cols) (if (and live (not explicit)) 2 0)))))


(defn- deref-thread
  "A session thread-id may be a plain string or an atom (the chat shell switches
  it on /fork); return the current value either way."
  [thread-id]
  (if (instance? clojure.lang.IDeref thread-id) @thread-id thread-id))

(def ^:private task-id-re #"faraday-[0-9a-f]{12}")

(defn- task-id-in
  "The faraday board-task id mentioned in `text`, or nil."
  [text]
  (re-find task-id-re (str text)))

(defn task-done-goal
  "A :goal-fn for run-turn!: met when the transcript shows the board task was
  actually moved to done — a task_set_status <task-id> done call whose
  immediately-following result is :ok. A refused call (claim-first guard) must
  not count: the loop has to keep going so the model can claim, then re-issue
  the done transition."
  [task-id]
  (fn [{:keys [entries]}]
    (boolean
     (some (fn [[call result]]
             (and (= :tool-call (:role call))
                  (= "task_set_status" (:name call))
                  (= task-id (:id (:args call)))
                  (= "done" (:status (:args call)))
                  (= :tool-result (:role result))
                  (= "task_set_status" (:name result))
                  (= :ok (:status result))))
           (partition 2 1 entries)))))

(defn active-goal
  "The :goal-fn for run-turn!: the task-done-goal for task-id, armed only when
  entries do not already show that task moved to done. A task completed in an
  earlier turn must not arm the judge for a later one - it would rule :goal-met
  before the first step and force-final every unrelated instruction (the
  5a1854e3 refusals). No task-id, or an already-done task, means there is no
  goal to track: the turn works normally."
  [task-id entries]
  (when task-id
    (let [g (task-done-goal task-id)]
      (when-not (g {:entries entries}) g))))

(defn chat-session
  "A headless chat: owns the transcript and drives the tool loop. Returns
  {:state (ratom {:messages :busy? :error}) :send! (fn text)
  :interrupt! (fn)}. The terminal TUI renders :state; the web console can
  render and drive the same :state, so both clients see one conversation.
  interrupt! asks a running turn to stop at the next step boundary; drain! does
  that and then waits for the turn to land, so the quit path can finish the turn
  before closing stores and shutting down the agent pool. :session-ref hands the
  session to the caller that owns the quit; :drain-ms overrides the join budget
  (default 5s)."
  [{:keys [call rescue-call exec system max-turns max-stall stores thread-id classify cfg memory hooks summarize reflect session-ref drain-ms]}]
  (let [state (r/atom {:messages (or (when (and stores thread-id)
                                      (try (session/resume stores (deref-thread thread-id))
                                           (catch Exception _ nil)))
                                    [])
                       :busy? false :error nil :redo [] :thinking nil :answer nil :eval nil})
        interrupt (atom false)
        turn-fut (atom nil)
        drain-budget (or drain-ms 5000)
        turn-guard
        ;; The turn's tool-call gate lives in faraday.harness.turn-guard; build
        ;; it over the classify seam so the guard layer lifts out of the
        ;; session unchanged.
        (turn-guard/make-turn-guard {:classify classify})
        turn-stream
        ;; The turn's event handlers live in faraday.harness.turn-stream; build
        ;; them over the chat state atom so the stream layer lifts out of the
        ;; session unchanged.
        (turn-stream/make-turn-stream {:state state})
        turn-persist
        ;; What a turn leaves behind lives in faraday.harness.turn-persist;
        ;; build it over the state atom, the store seam, the thread ref and
        ;; the reflect seam so the persistence layer lifts out unchanged.
        (turn-persist/make-turn-persist
          {:state state :stores stores :thread-ref thread-id
           :reflect reflect :deref-thread deref-thread})
        send! (fn [text]
                (let [text (str/trim (str text))]
                  (when (and (seq text) (not (:busy? @state)))
                    (let [from (count (:messages @state))
                          compressed? (atom false)
                          es (conj (:messages @state) {:role :user :content text})
                          task-id (last (keep task-id-in
                                              (map (fn [e] (or (:content e) (:text e)))
                                                   (filter #(= :user (:role %)) es))))]
                      (reset! interrupt false)
                      (swap! state assoc :busy? true :error nil :messages es :redo [])
                      (reset! turn-fut (future
                        (binding [turn/*interrupt* interrupt
                                  turn/*on-event* (:on-event turn-stream)
                                  turn/*on-delta* (:on-delta turn-stream)
                                  turn/*on-eval* (:on-eval turn-stream)]
                          (trace/with-span [_sp worker/tracer "turn" {:task task-id}]
                          (turn/run-turn! {:call call :rescue-call rescue-call :exec exec :system system
                                      :max-turns max-turns :max-stall max-stall
                                      :interrupt interrupt
                                      :goal-fn (active-goal task-id es)
                                      :thread-id (deref-thread thread-id)
                                      :crash-dir (some-> stores :dir)
                                      :on-compress! (fn [_] (reset! compressed? true))
                                      :cfg cfg :memory memory :hooks hooks :summarize summarize
                                      :guard (:guard turn-guard)}

                                     state es))
                        ;; What the turn leaves behind — the cleared turn
                        ;; fields, the hangup lesson and the ledger — lives in
                        ;; faraday.harness.turn-persist.
                        ((:after-turn! turn-persist) from compressed?))))))))
        sess {:state state :send! send! :interrupt! (fn [] (reset! interrupt true))
              ;; quit seam: stop the running turn at its next step boundary and
              ;; wait for it to land (persist its ledger, clear :busy?), so the
              ;; caller can close stores and shut down the agent pool without a
              ;; turn outliving shutdown-agents - the RejectedExecutionException
              ;; race that used to crash a quitting session. Returns the turn's
              ;; outcome, or :timeout when the turn is still running past the
              ;; budget; a tool that polls *interrupt* stops mid-flight.
              :drain! (fn []
                        (reset! interrupt true)
                        (when-let [f @turn-fut]
                          (deref f drain-budget :timeout)))}]
    (when session-ref (reset! session-ref sess))
    sess))


(defn system-with-context
  "The chat system prompt: `base` (the tool contract) plus the operator's
  injected context lines and remembered facts. Pure; chat-app calls it, tests
  pin it."
  ([base context-lines facts]
   (system-with-context base context-lines facts nil nil))
  ([base context-lines facts cells loop-lines]
   (cond-> base
     (seq context-lines)
     (str "\n\nContext:\n" (str/join "\n" context-lines))
     (seq cells)
     (str "\n\nContext cells (standing notes that ride every request; cell_show N expands, cell_add/cell_drop/cell_keep edit):\n"
          (str/join "\n" cells))
     (seq loop-lines)
     (str "\n\nLoop rules (editable via loop_get/loop_set):\n"
          (str/join "\n" loop-lines))
     (seq facts)
     (str "\n\nYou remember these facts from earlier sessions:\n" (pr-str facts)))))





(defn chat-app
  "The agentic chat component. `opts` accepts :system, :wrap, :model, :base-url,
  :api-key (the latter three override config/resolve-chat), :max-turns, and the
  two test seams :call (fn messages -> content) and :exec (fn name args ->
  result-map) that replace the real model and tool executor. Returns the
  component fn to hand to ui/run."
  [opts]
  (let [full-cfg (config/load-config opts)
        cfg (r/atom (llm/ensure-model (config/resolve-chat full-cfg opts)))
        ;; the deeper thinker for per-call escalation and for the rescue loops
        ;; comes ENTIRELY from configuration: the last configured rung of the
        ;; :escalation ladder (resolve-role overlays the rung's model/reasoning
        ;; on its provider); the :default role when no rung is configured.
        strong (config/resolve-role full-cfg (or (config/rescue-role full-cfg) :default) opts)
        cols (r/atom nil)
        breaker (atom {:failures 0 :open? false})
        usage (r/atom {:prompt_tokens 0 :completion_tokens 0 :total_tokens 0 :requests 0})
        ctx-cache (atom nil)
        call (or (:call opts)
                 (with-circuit-breaker breaker #(model-step @cfg strong % usage)))
        ;; rescue loops escalate to the configured deeper thinker when the setup
        ;; has one (last rung of the :escalation ladder); nil otherwise, and the
        ;; rescue guides the same model with the corrective brief instead.
        rescue-call (or (:rescue-call opts)
                        (when (config/rescue-role full-cfg)
                          (with-circuit-breaker breaker #(model-step strong strong % usage))))
        exec (or (:exec opts) exec/host-exec)
        add-egress! (:add-egress! opts)
        pool-info (:pool-info opts)
        warm! (:warm! opts)
        ;; flash classifier is live only on the real model path; a test
        ;; :call seam means a fake model, so stay hermetic (regex floor only)
        classify (when-not (:call opts)
                   (fn [text] (jev/probabilities @cfg text)))
        max-turns (or (:max-turns opts) 96)
        stores (:session opts)
        thread-id (:thread-id opts)
        thread-ref (atom thread-id)
        cwd (or (:cwd opts) (System/getProperty "user.dir"))
        branch (bootstrap/git-branch cwd)
        proj-root (:proj-root opts)
        harness (:harness opts)
        board (:board opts)
        board-ready? (boolean (and board harness))
        facts (when (and stores thread-id)
                (try (session/salient stores thread-id) (catch Exception _ nil)))
        system-fn (fn []
                    (let [resume (when (and harness board)
                                   (try
                                     (bootstrap/in-progress-lines (h/task-list @harness (:id board)))
                                     (catch Exception _ nil)))
                          uncommitted (bootstrap/git-uncommitted-lines cwd)]
                      (system-with-context
                       (or (:system opts) prompt/agentic-system)
                       (cond-> []
                         (:boot-context opts) (into (:boot-context opts))
                         (:sandbox-context opts) (conj (:sandbox-context opts))
                         (:context @cfg) (into (:context @cfg))
                         (seq resume) (into (cons "In-progress task (complete it this turn if asked):" resume))
                         (seq uncommitted) (into uncommitted))
                       facts
                       (cells/cells-lines (cells/read-cells (:memory stores)))
                       (loop/loop-lines (loop/read-loop proj-root)))))
        summarize-prompt
        ;; wrap-compress's :summarize seam: the prompt is already the finished
        ;; 7-section summary prompt (faraday.calculus.summary), so send it as a
        ;; single user turn on the strong provider at low effort — a plain
        ;; completion, not the tool-calling model-step. Usage lands in the same
        ;; ratom /cost reads. Throws on transport failure; wrap-compress falls
        ;; back to its deterministic fold.
        (fn [prompt] (render/summarize-prompt strong prompt usage))
        reflect!
        ;; learn-from-hangup: after a turn that faults/stalls, distill one
        ;; imperative lesson (with the operator's in-transcript guidance) and
        ;; persist it as a standing cell, so the same wall is paid for once.
        (fn [entries]
          (try
            (let [raw (str/trim (str (render/summarize-prompt strong (self/reflection-prompt entries) usage)))
                  note (self/parse-note raw)]
              (when (and note (seq (:summary note)))
                (self/add-improvement! proj-root note)
                (cells/add-cell! (:memory stores)
                                 (str "improvement: " (:summary note))
                                 (pr-str note))))
            (catch Exception _ nil)))
        sess (chat-session {:call call :rescue-call rescue-call :exec exec :system system-fn
                            :max-turns (or max-turns (:turn-budget (loop/read-loop proj-root)) 96)
                            :stores stores :thread-id thread-ref :classify classify
                            :memory (some-> stores :memory)
                            ;; cfg is a settings ratom; thread it as a 0-arity fn so
                            ;; a /settings change to the model/context window takes
                            ;; effect on the next turn (run-turn! derefs it once).
                            :cfg (fn [] @cfg)
                            :summarize summarize-prompt
                            :reflect reflect!
                            ;; the quit seam: the console hands back the live
                            ;; session so cmd-chat can drain a turn before the
                            ;; pool shuts down (see chat-session)
                            :session-ref (:session-ref opts)
                            :drain-ms (:drain-ms opts)})
        state (:state sess)
        interrupt! (:interrupt! sess)
        {:keys [pending? follow? draft picker toast dialog settings-cfg
                hist-idx tick splash-t0 splash-ms expanded copied]} (model/make-ui-state full-cfg)
        last-messages (atom (:messages @state))
        was-busy? (atom (:busy? @state))
        settings-path (or (:settings-file opts) (config/settings-file))
        _ (tui/every! 20
                      (fn []
                        ;; the splash plays on its own clock: the script's fastest
                        ;; hold is 18ms, so the 100ms spinner tick would step over
                        ;; the strike. Wall-clock elapsed keeps the timings honest
                        ;; and stops at total-ms — the animation plays once.
                        (when (empty? (:messages @state))
                          (when-not @splash-t0 (reset! splash-t0 (System/nanoTime)))
                          (let [ms (/ (- (System/nanoTime) @splash-t0) 1e6)]
                            (when (< ms splash/total-ms)
                              (reset! splash-ms ms))))))
        last-title (atom nil)
        ;; the active top-level view: :chats is the transcript, the rest are the
        ;; console's tabs rendered as read-only lists (F1-F7 / ctrl+arrows / tab
        ;; clicks switch). r/atom so a switch repaints the tree.
        view (r/atom :chats)
        ;; the cells tab's cursor: which cell the editor will live-edit
        cell-sel (r/atom 0)
        _ (tui/every! 100
                      (fn []
                        ;; the spinner animates during a turn, and the boot
                        ;; indicator animates while the sandbox warms. Without the
                        ;; boot half nothing repaints that line: the stages land in
                        ;; :boot-state from the warm's background thread, and a
                        ;; deref from another thread does not schedule a paint here,
                        ;; so the sequence froze on "○ boot starting…" until the
                        ;; operator typed something.
                        (when (or (:busy? @state)
                                  (let [bs (some-> (:boot-state opts) deref)]
                                    (and bs (not (:done? bs))))
                                  (empty? (:messages @state)))
                          (swap! tick inc))
                        (let [c (or (live-cols) 92)]
                          (when (not= c @cols) (reset! cols c)))
                        (let [msgs (:messages @state)
                              busy? (:busy? @state)]
                          (when (and @follow? (not (identical? msgs @last-messages)))
                            (reset! last-messages msgs)
                            (scroll-to-bottom!))
                          ;; a round that just finished re-pins the transcript to
                          ;; the bottom and re-arms follow, so the fresh answer is
                          ;; always on screen even if the operator scrolled up
                          ;; while it was working
                          (when (and @was-busy? (not busy?))
                            (reset! follow? true)
                            (scroll-to-bottom!)
                            ;; the model circuit breaker is per-turn, not
                            ;; per-session: a turn that failed 3 times must not
                            ;; poison every later turn — close it so the next
                            ;; message retries the model fresh
                            (swap! breaker assoc :failures 0 :open? false))
                          (reset! was-busy? busy?))
                        ;; the tab title tracks the agent the way dirge does:
                        ;; the phase in dirge's grammar, emitted only when it
                        ;; changes; console.clj resets it on exit
                        (reset! last-title
                                (term/set-tab-title! @last-title
                                                     (status/terminal-title @state @dialog)))
                        (when (and @pending? (not (:busy? @state)))
                          (reset! pending? false)
                          (let [text (str/trim (str @draft))]
                            (when (seq text)
                              (reset! draft "")
                              (reset! hist-idx nil)
                              (scroll-to-bottom!)
                              ((:send! sess) text))))))
        history-handlers
        ;; The history-recall update group lives in
        ;; faraday.harness.history-updates; build it over the transcript atom
        ;; and the composer atoms recall navigates, and destructure the handler
        ;; names so the /history dialog rows, the ctrl+p/ctrl+n keys and the
        ;; status bar's user count keep working unchanged.
        (history-updates/make-history-handlers
          {:state state :picker picker :hist-idx hist-idx :draft draft})
        {:keys [user-texts recall!]} history-handlers
        transcript-effects
        ;; The transcript's outward effects live in
        ;; faraday.harness.transcript-effects; build them over the transcript
        ;; atom, the two self-clearing signal atoms and the session-store seam,
        ;; and destructure the handler names so ctrl+x, the flash! call sites
        ;; and the /undo /redo /restore persistence keep working unchanged.
        (transcript-effects/make-transcript-effects
          {:state state :copied copied :toast toast
           :stores stores :thread-ref thread-ref})
        {:keys [copy-last-answer! flash! persist-transcript!]} transcript-effects
        settings-handlers
        ;; The settings update group lives in faraday.harness.settings-updates;
        ;; build it over the atoms + flash! this closure already holds.
        (settings-updates/make-settings-handlers
          {:settings-cfg settings-cfg :cfg cfg :dialog dialog
           :opts opts :flash! flash!})
        {:keys [save-settings! apply-settings! commit-edit! cancel-edit!]} settings-handlers
        board-tasks
        ;; The current project's tasks, or nil when the board is not ready.
        (fn [] (when board-ready?
                 (try (h/task-list @harness (:id board)) (catch Exception _ nil))))
        model-rows
        ;; /models: one row per provider alias, the active chat provider checked.
        (fn [] (model/model-rows @settings-cfg))
        effort-rows
        ;; /think: the reasoning rungs the llm effort knob accepts (low/high/max).
        (fn [] (model/effort-rows @cfg))
        compact!
        ;; /compact: ask the summarizer for a standing summary of the prefix, keep
        ;; the last few exchanges verbatim, and replace the transcript. Runs on a
        ;; worker thread so the TUI stays live; the :summarize seam makes it
        ;; testable without a network.
        (fn []
          (let [msgs (:messages @state)
                n (count msgs)]
            (cond
              (:busy? @state)
              (flash! "a turn is running — compact when it finishes")

              (< n 6)
              (flash! "nothing to compact yet")

              :else
              (let [keep (vec (take-last 4 msgs))
                    prefix (vec (drop-last 4 msgs))
                    transcript
                    (str/join
                     "\n"
                     (map (fn [e]
                            (str (name (or (:role e) :?)) ": "
                                 (str/trim (str (or (:content e) (:text e) (:name e) "")))))
                          prefix))
                    summarize (or (:summarize opts)
                                  #(render/summarize-transcript strong % usage))]
                (swap! state assoc :busy? true)
                (future
                  (try
                    (let [summary (summarize transcript)]
                      (swap! state assoc
                             :messages (into [{:role :system
                                               :content (str "Context so far: " summary)}]
                                             keep)
                             :busy? false)
                      (when (and stores @thread-ref)
                        (try
                          (session/persist! stores @thread-ref (:messages @state))
                          (catch Exception _ nil)))
                      (ui/on-gui
                       (fn []
                         (flash! (str "compacted " n " → " (inc (count keep)) " messages")))))
                    (catch Exception e
                      (swap! state assoc :busy? false)
                      (ui/on-gui
                       (fn []
                         (flash! (str "compact failed: " (or (ex-message e) "?"))))))))))))
        open-confirm!
        ;; Yes/no confirmation for a destructive action (Phase 2 #1 safety
        ;; primitive): the dialog poses `message` over the two fixed rows, and
        ;; confirming fires `on-confirm`, cancelling (or Esc) backs out. The
        ;; engine primitive is dialog/confirm-state; the shell fires the
        ;; callback when :activate lands on the confirm row.
        (fn [message on-confirm]
          (reset! dialog (dialog/confirm-state message on-confirm)))

        session-rows
        ;; The picker's rows: tab 0 is this folder's sessions, tab 1 every
        ;; session under the project tree. Each row carries :id so activation
        ;; can switch the chat to it.
        (fn [tab]
          (mapv (fn [s]
                  {:label (str (:short s) " · " (:turns s) " turns")
                   :value (if (zero? tab) "this folder" (:folder s))
                   :id (:id s)
                   :tab tab})
                (if (zero? tab)
                  (when stores (session/list-sessions stores))
                  (session/all-sessions (or proj-root cwd)))))
        open-dialog!
        ;; The sheet seam: a resolved :dialog command opens a modal sheet. Every
        ;; :sheet-id command now has a real sheet: /help, /settings, /config,
        ;; /history, /models, /think, /memory; /tree and /execs report their
        ;; honest empty state (no fanout, no async execs in the chat loop).
        (fn [kind & [extra]]
          (swap! picker assoc :open? false)
          (case kind
            :help (reset! dialog
                         {:kind :help
                          :items (mapv (fn [c]
                                         {:label (if (seq (:aliases c))
                                                   (str (:name c) " (" (str/join ", " (:aliases c)) ")")
                                                   (:name c))
                                          :value (:description c)
                                          :command c})
                                       (cmd/commands))
                          :selected 0 :filter "" :tab 0})
            (:settings :config) (reset! dialog
                                       {:kind kind
                                        :items (settings/rows-for-map @settings-cfg)
                                        :selected 0 :filter "" :tab 0})
            :history (reset! dialog
                             {:kind :history
                              :items (vec
                                      (map-indexed
                                       (fn [i text]
                                         (let [one (str/replace text "\n" " ")
                                               label (if (> (count one) 46)
                                                       (str (subs one 0 46) "…")
                                                       one)]
                                           {:label label
                                            :value (str (inc i) " ago")
                                            :text text}))
                                       (reverse (user-texts))))
                              :selected 0 :filter "" :tab 0})
            :sessions (reset! dialog
                             {:kind :sessions
                              :title "sessions"
                              :tabs ["This folder" "All"]
                              :items (session-rows 0)
                              :selected 0 :filter "" :tab 0})
            :models (reset! dialog
                            {:kind :models
                             :items (model-rows)
                             :selected 0 :filter "" :tab 0})
            :effort (reset! dialog
                            {:kind :effort
                             :items (effort-rows)
                             :selected 0 :filter "" :tab 0})
            :theme (reset! dialog
                            {:kind :theme
                             :title "themes"
                             :items (theme-picker/rows (themes/current))
                             :selected 0 :filter "" :tab 0})
            :memory (reset! dialog
                            {:kind :memory
                             :items (if (seq facts)
                                      (mapv (fn [[k v]] {:label (name k) :value (str v)}) facts)
                                      [{:label "no salient facts yet"
                                        :value "facts appear when a session closes"}])
                             :selected 0 :filter "" :tab 0})
            :tree (reset! dialog
                          {:kind :tree
                           :items [{:label "single agent"
                                    :value "the chat loop does not fan out yet"}]
                           :selected 0 :filter "" :tab 0})
            :execs (reset! dialog
                           {:kind :execs
                            :items [{:label "no running execs"
                                     :value "tools run synchronously per turn"}]
                            :selected 0 :filter "" :tab 0})
            :board (reset! dialog
                           {:kind :board
                            :items (taskboard/board-rows (or (:tasks extra) (board-tasks)))
                            :selected 0 :filter "" :tab 0})
            :tasks (reset! dialog
                           {:kind :tasks
                            :title (:title extra)
                            :items (mapv taskboard/task-row (:tasks extra))
                            :selected 0 :filter "" :tab 0})
            :task (reset! dialog
                          {:kind :task
                           :title (:title extra)
                           :items (taskboard/task-detail-rows (:task extra))
                           :selected 0 :filter "" :tab 0})))
        task-command!
        ;; /task: parse the rest and run add/list/show/start/close/set-status
        ;; against the harness taskboard. Mutations flash a one-line result;
        ;; list/show open the read-only :tasks/:task sheets. Every branch is a
        ;; thin call over the same h/ functions tools/dispatch exposes to the
        ;; model, so the shell and the agent stay on one surface.
        (fn [rest]
          (let [{:keys [sub positional flags]} (taskboard/parse-task-line rest)
                pid (:id board)]
            (if-not board-ready?
              (flash! "taskboard not ready — run `faraday init` in the project first")
              (case (or sub "list")
                "add"
                (let [title (or (:title flags)
                                (when (seq positional) (str/join " " positional)))]
                  (if (str/blank? title)
                    (flash! "usage: /task add <title> [--priority high] [--scope rel/path]")
                    (try
                      (let [sid (when-let [rel (:scope flags)]
                                  (some-> (h/scope-by-rel @harness pid rel) :id))
                            t (h/task-add! @harness {:project-id pid
                                                     :scope-id sid
                                                     :title title
                                                     :body (or (:body flags) "")
                                                     :priority (or (:priority flags) "normal")
                                                     :epic-id (:epic flags)
                                                     :assignee (:assignee flags)
                                                     :dedup-key (:dedup-key flags)})]
                        (flash! (str "added " (:id t))))
                      (catch Exception e
                        (flash! (str "task add failed: " (or (ex-message e) "?")))))))

                "list"
                (let [status (:status flags)
                      ts (h/task-list @harness pid :status status)]
                  (if (seq ts)
                    (open-dialog! :tasks {:title (or status "all tasks") :tasks ts})
                    (flash! (str "no tasks" (when status (str " with status " status))))))

                "show"
                (let [id (or (first positional) (:id flags))
                      t (and id (try (h/task @harness id) (catch Exception _ nil)))]
                  (if t
                    (open-dialog! :task {:title (str "task " (:id t)) :task t})
                    (flash! (str "no task " (or id "?")))))

                "start"
                (let [id (first positional)]
                  (if id
                    (try (let [t (h/task-start @harness id)]
                           (flash! (str (:id t) " → " (:status t))))
                         (catch Exception e (flash! (str "start failed: " (or (ex-message e) "?")))))
                    (flash! "usage: /task start <id>")))

                "close"
                (let [id (first positional)]
                  (if id
                    (try (let [t (h/task-set-status! @harness id "done")]
                           (flash! (str (:id t) " → " (:status t))))
                         (catch Exception e (flash! (str "close failed: " (or (ex-message e) "?")))))
                    (flash! "usage: /task close <id>")))

                "set-status"
                (let [id (first positional)
                      status (or (:status flags) (second positional))]
                  (if (and id status)
                    (try (let [t (h/task-set-status! @harness id status)]
                           (flash! (str (:id t) " → " (:status t))))
                         (catch Exception e (flash! (str "set-status failed: " (or (ex-message e) "?")))))
                    (flash! "usage: /task set-status <id> <status>")))

                ;; unknown verb — point at the supported surface
                (flash! "usage: /task add|list|show|start|close|set-status …")))))
        bg!
        ;; Run thunk on a worker thread; on error, flash "<prefix>: <msg>".
        (fn [prefix thunk]
          (future
            (try
              (thunk)
              (catch Exception e
                (ui/on-gui (fn [] (flash! (str prefix ": " (or (ex-message e) "?")))))))))
        loop-run-command!
        ;; /run <task-id|manifest.edn>: run a board task through the honesty
        ;; path, or run a loop manifest end to end, and flash a one-line result.
        (fn [rest]
          (let [rest (str/trim (str rest))]
            (cond
              (str/blank? rest)
              (flash! "usage: /run <task-id|manifest.edn>")

              (and board-ready?
                   (try (some? (h/task @harness rest)) (catch Exception _ nil)))
              (bg! "run failed"
                   (fn []
                     (let [r (run/run-task! proj-root rest)]
                       (ui/on-gui
                        (fn []
                          (flash! (str "task " (name (or (:agent-status r) :done))
                                   (if (:green? r) " ✓" " ✗"))))))))

              :else
              (let [f (java.io.File. rest)
                    manifest (when (.isFile f)
                               (try (edn/read-string (slurp f)) (catch Exception _ nil)))]
                (if-not (map? manifest)
                  (flash! (str "no task or manifest " rest))
                  (bg! "run failed"
                       (fn []
                         (let [r (run/run-manifest! (or proj-root cwd) manifest :task (:task manifest))]
                           (ui/on-gui
                            (fn []
                              (flash! (str "loop " (name (get-in r [:outcomes 0 :outcome :status] :done))))))))))))))
        spawn-command!
        ;; /spawn <manifest.edn> [N]: fan out N independent agents of one loop
        ;; manifest over the scheduler, then flash how many reached :done.
        (fn [rest]
          (let [tokens (str/split (str/trim (str rest)) #"\s+")
                path (first tokens)
                n (try (Long/parseLong (str (second tokens))) (catch Exception _ 1))
                f (when (seq path) (java.io.File. path))
                manifest (when (and f (.isFile f))
                           (try (edn/read-string (slurp f)) (catch Exception _ nil)))]
            (cond
              (not (map? manifest))
              (flash! "usage: /spawn <manifest.edn> [N]")

              (or (< n 1) (> n 64))
              (flash! "N out of range (1..64)")

              :else
              (bg! "spawn failed"
                   (fn []
                     (let [r (run/run-manifest! (or proj-root cwd) manifest :task (:task manifest) :n n)
                           done (count (filter #(= :done (get-in % [:outcome :status])) (:outcomes r)))]
                       (ui/on-gui (fn [] (flash! (str "spawned " done "/" n " done"))))))))))
        run-command!
        ;; The shell's action seam: a resolved command id becomes behaviour here,
        ;; exactly as nodecode maps a command name to an action. clear/quit are
        ;; wired first; :dialog commands open a sheet via open-dialog!.
        (fn [resolved]
          (let [c (:command resolved)]
            (if (some? (:sheet-id c))
              (open-dialog! (:sheet-id c))
              (case (:action-id c)
                :clear (do (swap! state assoc :messages [] :error nil)
                           (when (and stores @thread-ref)
                             (try (session/persist! stores @thread-ref [])
                                  (catch Exception _ nil)))
                           (flash! "session cleared"))
                :quit (tui/quit!)
                :status (flash! (str (count (:messages @state)) " messages · "
                                     (if (:busy? @state) "working" "idle")
                                     " · model " (or (:model @cfg) "faraday")))
                :init (let [p (settings/scaffold! settings-path)]
                        (flash! (str "settings at " p)))
                :learn (let [lesson (str/trim (str (:rest resolved)))]
                         (if (seq lesson)
                           (do (cells/add-cell! (:memory stores) (str "lesson: " lesson) lesson)
                               (flash! (str "learned: " lesson)))
                           (flash! "usage: /learn <lesson>")))
                :privacy (flash! "prompts go to the configured model provider; tools run locally")
                :cost (let [u @usage
                            p (long (or (:prompt_tokens u) 0))
                            c (long (or (:completion_tokens u) 0))
                            n (long (or (:requests u) 0))]
                        (flash! (str "↑" p " ↓" c " · " n " calls")))
                :compact (compact!)
                :export (let [target (try
                                       (bootstrap/export-session! (:messages @state) @thread-ref
                                                        (str/trim (str (:rest resolved)))
                                                        {:cwd cwd})
                                       (catch Exception e
                                         (flash! (str "export failed: " (or (ex-message e) "?")))
                                         nil))]
                          (when target
                            (flash! (str "saved " target))))
                :task (task-command! (:rest resolved))
                :undo (if-let [h (history-undo @state)]
                        (do (swap! state assoc :messages (:messages h) :redo (:redo h))
                            (persist-transcript!)
                            (flash! (str "rewound " (count (peek (:redo h))) " entries")))
                        (flash! "nothing to undo"))
                :redo (if-let [h (history-redo @state)]
                        (let [n (count (peek (:redo @state)))]
                          (swap! state assoc :messages (:messages h) :redo (:redo h))
                          (persist-transcript!)
                          (flash! (str "returned " n " entries")))
                        (flash! "nothing to redo"))
                :resume (if-let [id (some-> (:rest resolved) first str str/trim seq session/resolve-thread)]
                          (do (when (and stores @thread-ref)
                                (try (session/persist! stores @thread-ref (:messages @state))
                                     (catch Exception _ nil)))
                              (reset! thread-ref id)
                              (swap! state assoc
                                     :messages (or (try (session/resume stores id)
                                                        (catch Exception _ nil)) [])
                                     :redo [])
                              (flash! (str "opened " (session/short-thread-id id))))
                          (do (flash! "no such session — opening the picker")
                              (open-dialog! :sessions)))
                :fork (if (:busy? @state)
                        (flash! "a turn is running — fork after it")
                        (let [new-id (session/default-thread-id)]
                          (when (and stores @thread-ref)
                            (try (session/persist! stores @thread-ref (:messages @state))
                                 (catch Exception _ nil)))
                          (reset! thread-ref new-id)
                          (when (and stores new-id)
                            (try (session/persist! stores new-id (:messages @state))
                                 (catch Exception _ nil)))
                          (flash! (str "forked " new-id))))
                :run (loop-run-command! (:rest resolved))
                :spawn (spawn-command! (:rest resolved))
                :snapshot
                (if-let [dir (some-> stores :dir)]
                  (let [p (image/snapshot! dir {:thread-id @thread-ref
                                                :messages (:messages @state)
                                                :redo (:redo @state)
                                                :usage @usage})]
                    (when p (bus/publish! :image/snapshot {:path p :thread-id @thread-ref}))
                    (if p (flash! (str "snapshot saved " p)) (flash! "snapshot failed")))
                  (flash! "no session store — snapshot unavailable"))
                :restore
                (let [dir (some-> stores :dir)
                      path (or (not-empty (str/trim (str (:rest resolved))))
                               (str dir "/snapshot.jimg"))]
                  (if (and dir (.isFile (java.io.File. path)))
                    (try
                      (let [v (image/restore! path)
                            msgs (or (:messages v) (when (vector? v) v) [])]
                        (swap! state assoc :messages msgs :redo (or (:redo v) []) :error nil)
                        (persist-transcript!)
                        (bus/publish! :image/restore {:path path :messages (count msgs)})
                        (flash! (str "restored " (count msgs) " messages from " path)))
                      (catch Exception e
                        (flash! (str "restore failed: " (or (ex-message e) "?")))))
                    (flash! (str "no snapshot at " path))))
                :world
                (if-let [dir (some-> stores :dir)]
                  (try
                    (let [{:keys [path stubbed]} (image/world-dump! dir)]
                      (flash! (str "world image " path
                                   (when (seq stubbed) (str " · " (count stubbed) " stubs")))))
                    (catch Exception e
                      (flash! (str "world dump failed: " (or (ex-message e) "?")))))
                  (flash! "no session store — world dump unavailable"))
                :allow
                (if add-egress!
                  (let [s (str/trim (str (:rest resolved)))
                        [domain port] (let [[d p] (str/split s #":" 2)]
                                        [d (when (seq p) (try (Long/parseLong p) (catch Exception _ nil)))])]
                    (if (seq domain)
                      (try
                        (add-egress! {:domain domain :port (or port 443)})
                        (flash! (str "allowed egress to " domain
                                     (when port (str ":" port))
                                     " — tell the agent to retry"))
                        (catch Exception e
                          (flash! (str "allow failed: " (or (ex-message e) "?")))))
                      (flash! "usage: /allow github.com[:443]")))
                  (flash! "no sandbox (start with --exec sandbox) — nothing to allow"))
                :pool
                (if pool-info
                  (let [info (pool-info)]
                    (if (:warm? info)
                      (flash! (str "pool warm" (when (:busy? info) " (busy)")
                                   " · ip " (:ip info) " · tap " (:tap info)))
                      (flash! "pool cold — no VM booted yet (run /vm-start to warm it)")))
                  (flash! "no sandbox (start with --exec sandbox) — no pool"))
                :vm-start
                (if warm!
                  (try
                    (warm!)
                    (flash! "sandbox VM warmed")
                    (catch Exception e
                      (flash! (str "warm failed: " (or (ex-message e) "?")))))
                  (flash! "no sandbox (start with --exec sandbox) — nothing to warm"))
                (flash! (str (:name c) " — not wired yet"))))))
        dialog-handlers
        ;; The dialog cursor/navigation update group lives in
        ;; faraday.harness.dialog-updates; build it over the atoms this closure
        ;; holds and destructure the handler names so dialog-activate!,
        ;; dialog-key! and the :on-close wiring keep working unchanged.
        (dialog-updates/make-dialog-handlers
          {:dialog dialog :settings-cfg settings-cfg
           :apply-settings! apply-settings!})
        {:keys [close-dialog! selected-dialog-item! toggle-settings-row! step-settings-row!]} dialog-handlers
        open-cell-editor!
        ;; Live-edit the selected cell: the dialog's editor seam, committing by
        ;; dropping the old seq and adding the edited body — a cell is a promoted
        ;; jolt clj, so editing it in place is the point.
        (fn []
          (let [cs (cells/read-cells (:memory stores)) i @cell-sel]
            (when-let [c (nth cs i nil)]
              (swap! dialog assoc :editor
                     {:label (str "cell " (:seq c) " — live edit")
                      :value (:body c)
                      :on-activate (fn []
                                     (cells/drop-cells! (:memory stores) [(:seq c)])
                                     (cells/add-cell! (:memory stores) (:body c))
                                     (close-dialog!))}))))
        dialog-activate!
        ;; Enter on a row runs it. /help rows carry the full command, so
        ;; activating one re-runs the command exactly as if it had been typed.
        ;; /settings toggles booleans in place and opens the value editor for
        ;; strings/numbers; /config, /memory, /tree and /execs are read-only.
        ;; /history picks the row's text into the composer; /models and /think
        ;; (effort) select a provider or reasoning rung and persist it.
        (fn []
          (when-let [it (selected-dialog-item!)]
            (case (:kind @dialog)
              :settings
              (cond
                (= :toggle (:kind it))
                (toggle-settings-row!)

                (= :value (:kind it))
                (swap! dialog assoc :editor
                       {:path (:path it) :label (:label it) :desc (:desc it)
                        :type (:type it)
                        :value (if (:masked? it)
                                 ""
                                 (str (get-in @settings-cfg (:path it))))})

                :else nil)

              :history
              (do (close-dialog!)
                  (reset! draft (:text it))
                  (reset! hist-idx nil))

              :sessions
              (do (close-dialog!)
                  (when (and stores @thread-ref)
                    (try (session/persist! stores @thread-ref (:messages @state))
                         (catch Exception _ nil)))
                  (reset! thread-ref (:id it))
                  (swap! state assoc
                         :messages (or (try (session/resume stores (:id it))
                                            (catch Exception _ nil)) [])
                         :redo [])
                  (flash! (str "opened " (:short it))))

              :models
              (do (save-settings! (assoc-in @settings-cfg [:chat :provider] (:id it))
                                  [:chat :provider])
                  (swap! dialog assoc :items (model-rows))
                  (flash! (str "chat provider → " (name (:id it)))))

              :effort
              (do (save-settings! (assoc-in @settings-cfg [:chat :reasoning] (:id it))
                                  [:chat :reasoning])
                  (swap! dialog assoc :items (effort-rows))
                  (flash! (str "reasoning → " (:id it))))

              (:config :memory :tree :execs) nil
              :confirm
              (let [choice (dialog/confirm-choice @dialog)]
                (close-dialog!)
                (when (= :confirm choice)
                  (when-let [f (:on-confirm @dialog)] (f))))
              :theme
              (do (themes/select! (:id it))
                  (close-dialog!)
                  (flash! (str "theme → " (:id it))))
              ;; default: help and any sheet whose rows carry a :command
              (do (close-dialog!)
                  (when-let [c (:command it)]
                    (run-command! {:command c}))))))
        dialog-key!
        ;; The dialog's :on-key, bubbled from its :focus-sink. Mapped keys move
        ;; the cursor / toggle / fold / filter; enter activates; everything else
        ;; declines (esc then falls through to the overlay's :on-close).
        (fn [ev]
          (when @dialog
            (if (:editor @dialog)
              ;; value editor: the entry owns typing; enter commits (entry
              ;; :on-activate), esc cancels (editor overlay :on-close). Decline
              ;; everything else so it falls through to the overlay.
              false
              (if-let [action (dialog/key-action ev (seq (:tabs @dialog)))]
                (do (cond
                      ;; staged Esc: a standing query clears first; an empty one
                      ;; closes (Phase 2 #1 precise restore).
                      (= [:escape] action)
                      (if (= [:clear] (dialog/escape-outcome @dialog))
                        (swap! dialog #(dialog/apply-action % [:escape]))
                        (close-dialog!))

                      (= [:toggle] action)
                      (if (= :settings (:kind @dialog))
                        (toggle-settings-row!)
                        (swap! dialog #(dialog/apply-action % action)))

                      ;; Left/right on a /settings dialog steps the selected
                      ;; integer row (Phase 2 #3); elsewhere the arrows fold.
                      (and (= :fold (first action)) (= :settings (:kind @dialog)))
                      (step-settings-row! (if (= :left (second action)) -1 1))

                      (= :activate (first action))
                      (dialog-activate!)

                      :else
                      (do (swap! dialog #(dialog/apply-action % action))
                          ;; The sessions picker refills its rows per tab: This
                          ;; folder vs All, the same split nodecode's /sessions has.
                          (when (= :sessions (:kind @dialog))
                            (swap! dialog assoc :items (session-rows (:tab @dialog)) :selected 0))))
                    true)
                false))))
        clear-draft!
        ;; A typed-alone command consumes itself: the composer empties, recall
        ;; resets, and the picker closes, so the next keystroke starts a fresh
        ;; line — the same lifecycle nodecode gives an executed command.
        (fn []
          (reset! draft "")
          (reset! hist-idx nil)
          (swap! picker assoc :open? false))
        complete!
        (fn []
          (let [matches (cmd/match-commands (cmd/filter-text (str @draft)))
                sel (min (:selected @picker) (max 0 (dec (count matches))))]
            (when (and (seq matches) (>= sel 0))
              (let [c (nth matches sel)]
                (reset! draft (str (:matched c) " "))
                (reset! hist-idx nil)
                (swap! picker assoc :open? false)))))
        send!
        (fn []
          (let [text (str/trim (str @draft))]
            (cond
              (empty? text) nil

              (:busy? @state)
              ;; sending while the agent is working interrupts the running turn
              ;; and stages the message; the draft stays in the composer so it
              ;; can be edited or cleared until the turn stops and it lands
              (do (interrupt!)
                  (reset! pending? true))

              :else
              (do (reset! draft "")
                  (reset! pending? false)
                  (reset! follow? true)
                  (reset! hist-idx nil)
                  (scroll-to-bottom!)
                  ((:send! sess) text)))))]
    (fn []
      (let [{:keys [messages thinking answer eval busy? error]} @state
            wrap (wrap-width opts (or @cols (live-cols) 92))
            ccfg @cfg
            _ (when-not (and (identical? messages (:msgs @ctx-cache))
                             (identical? ccfg (:cfg @ctx-cache)))
                (reset! ctx-cache {:msgs messages :cfg ccfg
                                   :readout (ctx/context-estimate ccfg (turn/build-messages (system-fn) messages))}))
            ctx-est (:readout @ctx-cache)]
        [:vbox {:spacing 0 :padding [0 1 0 1]
                :bg (themes/color :canvas)
                :on-key (fn [ev]
                          (cond
                            ;; esc while the agent is working stops/kills the
                            ;; turn immediately and stages the draft, so a steer
                            ;; lands now, not at the next step boundary
                            (and busy? (= :escape (:type ev)))
                            (do (interrupt!)
                                (when (seq (str/trim (str @draft)))
                                  (reset! pending? true))
                                true)

                            (and (:open? @picker) (k/match? ev "up"))
                            (do (swap! picker #(cmd/picker-step (str @draft) % :up)) true)

                            (and (:open? @picker) (k/match? ev "down"))
                            (do (swap! picker #(cmd/picker-step (str @draft) % :down)) true)

                            (and (:open? @picker) (k/match? ev "tab"))
                            (do (complete!) true)

                            (and (:open? @picker) (= :escape (:type ev)))
                            (do (swap! picker assoc :open? false) true)

                            (k/match? ev "enter")
                            (let [draft-text (str/trim (str @draft))]
                              (if (:open? @picker)
                                (do (let [matches (cmd/match-commands (cmd/filter-text draft-text))
                                          sel (min (:selected @picker) (max 0 (dec (count matches))))]
                                      (when (and (seq matches) (>= sel 0))
                                        (when-let [resolved (cmd/resolve-command (:matched (nth matches sel)))]
                                          (run-command! resolved))))
                                    (clear-draft!)
                                    true)
                                (if-let [resolved (cmd/resolve-command draft-text)]
                                  (do (run-command! resolved) (clear-draft!) true)
                                  false)))

                            (k/match? ev "ctrl+x") (do (copy-last-answer!) true)
                            ;; F1-F7 switch the top-level view across the shared
                            ;; route table's pages, the TUI half of the console's
                            ;; clickable tab bar.
                            (some (fn [n]
                                    (when (k/match? ev (str "f" n))
                                      (reset! view (nth [:chats :runs :sandboxes :cells :workflows
                                                         :board :settings] (dec n)))
                                      true))
                                  (range 1 8))
                            true
                            (k/match? ev "ctrl+p") (do (recall! :prev) true)
                            (k/match? ev "ctrl+n") (do (recall! :next) true)
                            ;; fold mouse reporting off so the terminal's native
                            ;; drag-select and copy take over, or back on
                            ;; the cells tab: ↑↓ walk the cells, enter live-edits
                            ;; the selected one in the dialog's editor.
                            (and (= @view :cells) (k/match? ev "up"))
                            (do (swap! cell-sel max 0 (dec @cell-sel)) true)
                            (and (= @view :cells) (k/match? ev "down"))
                            (do (swap! cell-sel (fn [i] (min (max 0 (inc i))
                                                             (dec (count (cells/read-cells (:memory stores)))))))
                                true)
                            (and (= @view :cells) (k/match? ev "enter"))
                            (do (open-cell-editor!) true)
                            (k/match? ev "ctrl+g") (do (mouse/toggle-mouse-fold!) true)
                            (or (k/match? ev "up") (k/match? ev "down")
                                (k/match? ev "pgup") (k/match? ev "pgdn")
                                (k/match? ev "home") (k/match? ev "end"))
                            (do (transcript-scroll! ev follow?) true)))}
         ;; the bar stays out of the way on narrow terminals — the F-keys and
         ;; ctrl+arrows still switch views when it is hidden
         (when (>= (or @cols 80) 70)
           (views/tab-bar {:view @view :on-select (fn [p] (reset! view p))}))
         (if (= @view :chats)
           (views/transcript-area {:messages messages :thinking thinking
                                   :answer answer :eval eval :expanded expanded
                                   :wrap wrap :splash-frame (splash/frame-at @splash-ms)
                                   :cols @cols :rows (live-rows)})
           (if (= @view :board)
             (views/board-view {:rows (taskboard/board-rows (board-tasks))})
             (views/list-view
              (case @view
                :promote {:title "promote"
                          :items (let [ps (promote/promotables (:memory stores))]
                                   (concat (mapv (fn [c] (str "cell " (:id c) " " (:title c))) (:cells ps))
                                           (mapv (fn [w] (str "workflow " (:id w))) (:workflows ps))))
                          :footer "promote a cell clj or a workflow — same seam as the console"}
                :sandboxes {:title "sandboxes"
                            :items (try (mapv str (pool-info)) (catch Exception _ ["pool info unavailable"]))
                            :footer "live VM pool"}
                :cells {:title "cells"
                        :items (cells/cells-lines (cells/read-cells (:memory stores)))
                        :sel @cell-sel
                        :footer "↑↓ move · enter live-edits the cell"}
                :runs {:title "runs" :items ["no runs yet — /run starts one"] :footer nil}
                :workflows {:title "workflows"
                            :items (mapv (fn [k] (str (name k) " — default workflow"))
                                         (keys wf/default-workflows))
                            :footer "run_workflow takes these manifests"}
                {:title (name (or @view :home)) :items [] :footer nil}))))
         (views/status-bar {:busy? busy? :tick @tick
                            :messages messages :thinking thinking :answer answer
                            :boot (some-> (:boot-state opts) deref)
                            :model (:model @cfg)
                            :hist-idx @hist-idx :user-count (count (user-texts))
                            :pending? @pending? :follow? @follow?
                            :toast @toast :copied @copied})
         (when error
           [:label {:label (str "⚠ " error) :color (themes/color :danger)}])
         (when (:open? @picker)
           (render/command-dropdown (cmd/match-commands (cmd/filter-text (str @draft)))
                             (:selected @picker)))
         (when @dialog
           (if-let [ed (:editor @dialog)]
             (dialog/editor-view
              {:label (or (:desc ed) (:label ed))
               :value (:value ed)
               :on-change (fn [t] (swap! dialog assoc-in [:editor :value] t))
               :on-activate commit-edit!
               :on-close cancel-edit!})
             (dialog/dialog-view
              {:title (or (:title @dialog) (name (:kind @dialog)))
               :items (:items @dialog)
               :selected (:selected @dialog)
               :filter (:filter @dialog)
               :filter? true
               :footer (case (:kind @dialog)
                         :settings "↑↓ move · type filter · enter toggle/edit · esc close"
                         :config "read-only · ↑↓ move · type filter · esc close"
                         "↑↓ move · type filter · enter run · esc close")
               :max-rows 12 :width 64
               :on-close close-dialog!
               :on-key dialog-key!})))
         (views/composer-row {:draft @draft :busy? busy? :cols @cols :follow? @follow?
                              :on-change (fn [t]
                                           (reset! draft t)
                                           (if (cmd/completing? t)
                                             (swap! picker #(cmd/picker-step t % :open))
                                             (swap! picker assoc :open? false)))
                              :on-activate send!})
         (views/footer-bar {:branch branch :thread-id @thread-ref :cwd cwd
                            :usage @usage :ctx ctx-est :model (:model ccfg)})
]))))
