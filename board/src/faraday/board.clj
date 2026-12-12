;; The single source of truth for the UI: one glimmer ratom holding the full
;; control-plane model. wrap-datastar subscribes each SSE connection to the
;; cells its last render dereffed, so a swap! here pushes the change to every
;; open tab (batched per tick).
(ns faraday.board
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [glimmer.ratom :as ratom]
            [faraday.board.chat :as chat]
            [faraday.board.composer :as composer]
            [faraday.board.runtime :as rt]
            [faraday.mycelium.store :as ws]))

(def board
  (ratom/atom {:heartbeat 0
               :plane {:budget {:cpu 4 :mem-mb 4096}
                       :used {:cpu 0 :mem-mb 0} :granted 0 :waiting 0}
               :pool {:warm 0 :total 0 :snapshots 0 :sandboxes []}
               :gate [] :runs [] :calls [] :workflows [] :cells [] :workflow-defs [] :faults []
               :policies [] :egress [] :image "" :notice nil
               :dry-result nil :thread-detail nil :bench nil
               :chats (chat/new-store)
               :composer (composer/new-store)}))

(def bench-path "/tmp/jolt-bench-results.edn")

(defn read-bench!
  "Read the shared benchmark-results file written by the loadtest probe."
  []
  (try
    (let [f (java.io.File. bench-path)]
      (when (.isFile f)
        (edn/read-string (slurp f))))
    (catch Exception _ nil)))

(defn sample!
  "Read live counters (plane stats, pool, RAP calls) into the board."
  [runtime]
  (swap! board assoc
         :heartbeat (System/currentTimeMillis)
         :plane (rt/plane-stats runtime)
         :pool (assoc (rt/pool-stats runtime) :sandboxes (rt/list-sandboxes runtime))
         :calls (rt/list-calls runtime)
         :workflows (rt/list-workflows runtime)
         ;; the store's definitions, so the Workflows view has workflows to
         ;; manage and not only runs of them
         :workflow-defs (ws/list-workflows)
         :bench (read-bench!)))

(defn seed-config!
  "One-time: put the static policy/egress/image config into the board."
  [runtime]
  (swap! board assoc
         :policies (vec (:policies runtime))
         :egress (mapv val (sort-by key (:egress runtime)))
         :image (:image runtime)))

(defn show-dry-result!
  "Persist a simulator decision so the live Policy view keeps rendering it."
  [d]
  (swap! board assoc :dry-result d))

(defn show-thread!
  "Persist the selected thread + messages so the live Threads view keeps them."
  [tid msgs]
  (swap! board assoc :thread-detail {:thread-id tid :msgs msgs}))

;; ---- M3 (nc-D613): the flat multi-chat session surface ----------------------
;; The chat store rides the board ratom (:chats), so wrap-datastar streams every
;; fold to the open tabs. Each mutator lifts the leaf's pure store fn onto the
;; ratom; the console's chat adapter (faraday.console.chat) drives a turn through
;; these and a call seam.

(defn chat-send!
  "Send `text` in `chat-id`: the board's chat store records the user message and
  starts the turn."
  [chat-id text]
  (swap! board (fn [b] (assoc b :chats (chat/send-message (:chats b) chat-id text)))))

(defn chat-apply!
  "Fold one stream-event into `chat-id`'s render state."
  [chat-id event]
  (swap! board (fn [b] (assoc b :chats (chat/apply-event (:chats b) chat-id event)))))

(defn chat-steer!
  "Steer `text` into `chat-id`'s running turn."
  [chat-id text]
  (swap! board (fn [b] (assoc b :chats (chat/steer (:chats b) chat-id text)))))

(defn chat-interrupt!
  "Interrupt `chat-id`'s running turn."
  [chat-id]
  (swap! board (fn [b] (assoc b :chats (chat/interrupt (:chats b) chat-id)))))

;; ---- M4 (nc-BD41): the composer surface ---------------------------------------
;; The composer store rides the board ratom (:composer), so wrap-datastar
;; streams every change to the open tabs - the draft, the attachments riding the
;; next prompt, and the tool approval the composer surfaces. The console's
;; composer adapter (faraday.console.composer) lifts Ring requests onto these;
;; the approval request itself is system-side (the turn driver surfaces it).

(defn composer-set-draft!
  "Set `chat-id`'s draft in the board's composer store."
  [chat-id text]
  (swap! board (fn [b] (assoc b :composer (composer/set-draft (:composer b) chat-id text)))))

(defn composer-attach!
  "Attach `path` as `kind` to `chat-id`'s composer: it rides the next prompt."
  [chat-id kind path]
  (swap! board (fn [b] (assoc b :composer (composer/attach (:composer b) chat-id kind path)))))

(defn composer-request-approval!
  "Surface the tool approval for `chat-id` in the composer store: the draft
  and the attachments ride through untouched."
  [chat-id approval]
  (swap! board (fn [b] (assoc b :composer (composer/request-approval (:composer b) chat-id approval)))))

(defn composer-resolve-approval!
  "Settle `chat-id`'s approval with `verdict` (:approved / :denied)."
  [chat-id verdict]
  (swap! board (fn [b] (assoc b :composer (composer/resolve-approval (:composer b) chat-id verdict)))))

(defn- decision-for [result]
  (case (:status result)
    :ok :allow
    :denied :deny
    :error :error
    (:status result)))

(defn record-run!
  "Called from the runtime's run-hook when a run reaches its terminal frame:
  append a gate decision row and a run row so Runs/Overview/Threads show it."
  [call result]
  (let [args (:args call)
        agent (or (:owner call) (:thread-id call) "?")
        now (System/currentTimeMillis)
        status (:status result)
        egress-ref (let [eg (:egress args)]
                     (cond (string? eg) eg
                           (map? eg) (or (:ref eg) (:egress-id eg) "inline")
                           :else "none"))
        gate-row {:request-id (or (:request-id result) (:call-id call))
                  :principal agent
                  :action "RunSandbox"
                  ;; a run with no image says so, rather than printing a placeholder
                  ;; that reads like data
                  :resource (or (:image args) "no image")
                  :decision (name (decision-for result))
                  :ts now}
        run-row {:request-id (or (:request-id result) (:call-id call))
                 :thread-id (or (:thread-id result) (:thread-id call))
                 :agent agent
                 :tool (or (:name call) "run_shell")
                 :argv (str/join " " (or (:argv args) []))
                 :egress egress-ref
                 :status (name status)
                 :exit (:exit result)
                 :stdout (:stdout result)
                 :error (or (get-in result [:error :message])
                            (:error result)
                            (when (:type result) (name (:type result))))
                 :ts now}]
    (swap! board
      (fn [b]
        (-> b
            (update :gate (fn [g] (take 30 (cons gate-row g))))
            (update :runs (fn [rs] (take 60 (cons run-row rs))))
            (assoc :notice (case status
                             :denied (str "DENIED  " agent "  egress=" egress-ref)
                             :error  (str "FAULT  " agent "  " (or (:error result) "error"))
                             nil)))))))

(defn record-fault!
  "Called when run-sandbox! throws (e.g. kvm pre-flight failure): append a fault
  row and surface it as the topbar notice, so a dead sandbox is never silent."
  [call msg]
  (let [agent (or (:owner call) (:thread-id call) "?")]
    (swap! board
      (fn [b]
        (-> b
            (update :faults (fn [fs] (take 20 (cons {:agent agent :error msg
                                                     :ts (System/currentTimeMillis)} fs))))
            (assoc :notice (str "FAULT  " agent "  " msg)))))))

(defn start-sampler!
  "Sample every interval-ms on a thread until the returned stop fn runs."
  [runtime interval-ms]
  (let [stop? (atom false)]
    (future
      (loop []
        (when-not @stop?
          (sample! runtime)
          (Thread/sleep interval-ms)
          (recur))))
    (fn [] (reset! stop? true))))
