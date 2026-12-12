;; faraday.board.chat - M3 (nc-D613): the chat session leaf, the console's
;; flat multi-chat store (nodecode model, decision 12: a flat map of
;; chat-id -> chat, no session tree; dsh's project grouping is a later ask).
;;
;; Pure data-and-functions only - no Ring request, no IO, no host interop, and
;; no faraday.harness require (M0 broke the board -> harness edge): the leaf
;; carries its own fold over the stream-event vocabulary, and the lockstep
;; canary (faraday.harness.console-chat-test) pins it against
;; faraday.harness.stream/fold-event so the two can never drift. The console
;; adapter (faraday.console.chat) lifts Ring requests onto this and drives a
;; turn through a call seam; the board ratom carries the store (:chats) so
;; wrap-datastar streams every fold to the open tabs.
;;
;; A chat is {:id :title :messages :turn :steered :thinking :answer :eval
;; :error}: the messages are the transcript (user/assistant/tool-call roles),
;; :turn is nil/:running/:done/:interrupted, :steered is the queue of texts
;; injected into the running turn, and the last four are the live render
;; regions the fold maintains (the shape the TUI and the web console share).
;;
;; Every store operation is total on any input (writ's :total): a value that is
;; not a usable store is normalised to a fresh one, so a stray value never
;; crashes the console - the same defensive posture as the session and routes
;; leaves.
(ns faraday.board.chat
  (:require [clojure.string :as str]))

;; ---- the live-tail caps: the same bounds the harness stream carries ---------
;; (duplicated, not required: M0 forbids the board -> harness edge; the
;; lockstep canary pins the two folds event-for-event.)

(def ^:private max-live-lines 80)
(def ^:private max-live-chars 4000)

(defn- live-tail
  "Cap live transcript text (thinking or tool output) to a bounded tail - at
  most 80 lines and 4000 chars - so a long reasoning stream or a flood cannot
  swamp the render; the persisted entry keeps the full text."
  [s]
  (let [s (str (or s ""))
        s (if (> (count s) max-live-chars)
            (subs s (- (count s) max-live-chars))
            s)
        lines (str/split-lines s)]
    (if (> (count lines) max-live-lines)
      (str/join "\n" (take-last max-live-lines lines))
      s)))

;; ---- the fold: one stream-event into the chat's render state ----------------

(defn- fold-event
  "Pure reducer: fold one stream-event into the chat's render state
  {:messages .. :thinking .. :answer .. :eval .. :error ..}. The keys outside
  the render state (:id :title :turn :steered) pass through untouched, so the
  fold runs directly on a whole chat. A non-map event folds nothing (the kind
  is absent, the case falls through), and an unknown kind is ignored (SPEC:
  clients render the variants they understand and ignore the rest). Lockstep
  with faraday.harness.stream/fold-event, pinned by the canary test."
  [state event]
  (let [{:keys [kind text tool-call error]} (when (map? event) event)]
    (case kind
      "thinking-chunk"
      (assoc state :thinking (when (seq (str text)) (live-tail text)))

      "answer-chunk"
      (assoc state :answer (when (seq (str text)) (live-tail text)))

      "text-chunk"
      (update state :eval #(live-tail (str (or % "") text "\n")))

      "completion"
      ;; the thought rides onto the answer it produced, so the card stays in the
      ;; transcript (and the session ledger) after the live region clears
      (let [thought (:thinking state)]
        (-> state
            (update :messages conj (cond-> {:role :assistant :content text}
                                     (seq thought) (assoc :thinking thought)))
            (assoc :thinking nil :answer nil)))

      "tool-call"
      (-> state
          (update :messages conj (cond-> {:role :tool-call
                                          :name (:name tool-call)
                                          :args (:args tool-call)}
                                  (:display-as tool-call)
                                  (assoc :display-as (:display-as tool-call))))
          (assoc :thinking nil :answer nil))

      "error"
      (-> state
          (update :messages conj {:role :assistant :content (or (:message error) "error")})
          (assoc :error (or (:message error) "error")
                 :thinking nil :answer nil))

      state)))

;; ---- the flat multi-chat store ----------------------------------------------

(defn new-store
  "The empty store: no chats yet."
  []
  {:chats {}})

(defn- new-chat
  [chat-id title]
  {:id chat-id
   :title (or title (str chat-id))
   :messages []
   :turn nil
   :steered []
   :thinking nil :answer nil :eval nil :error nil})

(defn- normalize
  "Any input as a usable store: a map whose :chats is a map. Anything else
  becomes a fresh empty store, so every store operation is total (writ's
  :total) and a stray value never crashes the console."
  [store]
  (if (and (map? store) (map? (:chats store)))
    store
    (new-store)))

(defn chat
  "The chat `chat-id` names, or nil."
  [store chat-id]
  (get-in store [:chats chat-id]))

(defn add-chat
  "Add a chat to the store, idempotently: a chat that already exists keeps its
  transcript (re-adding is a no-op, so a reload never clobbers a live chat).
  The chat's title defaults to its id."
  [store chat-id]
  (update (normalize store) :chats
          (fn [chats]
            (if (contains? chats chat-id)
              chats
              (assoc chats chat-id (new-chat chat-id nil))))))

(defn- ensure-chat
  "The store with `chat-id` present (creating an empty chat when absent), so a
  stray event or steer can never crash the store."
  [store chat-id]
  (let [store (normalize store)]
    (update store :chats
            (fn [chats] (assoc chats chat-id (or (get chats chat-id) (new-chat chat-id nil)))))))

(defn send-message
  "Send `text` in `chat-id`: append the user message and start the turn
  (:turn :running), resetting the live regions and the steer queue - a new
  message begins a new turn, whatever the previous one left live."
  [store chat-id text]
  (let [store (ensure-chat store chat-id)]
    (update-in store [:chats chat-id]
               (fn [c]
                 (-> c
                     (update :messages conj {:role :user :content text})
                     (assoc :turn :running :steered []
                            :thinking nil :answer nil :eval nil :error nil))))))

(defn apply-event
  "Fold one stream-event into `chat-id`'s render state. A completion or an
  error ends the turn (:turn :done); the chunks and tool-calls leave it
  running. The fold is the leaf's own copy of the harness fold (lockstep)."
  [store chat-id event]
  (let [store (ensure-chat store chat-id)]
    (update-in store [:chats chat-id]
               (fn [c]
                 (let [folded (fold-event c event)]
                   (case (:kind event)
                     ("completion" "error") (assoc folded :turn :done)
                     folded))))))

(defn steer
  "Steer `text` into the running turn of `chat-id`: the text queues on
  :steered for the turn to pick up. A turn that is not running (:turn not
  :running) is left untouched - steering a finished chat is a no-op."
  [store chat-id text]
  (let [store (ensure-chat store chat-id)]
    (update-in store [:chats chat-id]
               (fn [c]
                 (if (= :running (:turn c))
                   (update c :steered conj text)
                   c)))))

(defn interrupt
  "Interrupt the running turn of `chat-id`: the turn ends (:turn :interrupted)
  and the live regions clear. A turn that is not running is left untouched."
  [store chat-id]
  (let [store (ensure-chat store chat-id)]
    (update-in store [:chats chat-id]
               (fn [c]
                 (if (= :running (:turn c))
                   (assoc c :turn :interrupted :thinking nil :answer nil :eval nil)
                   c)))))
