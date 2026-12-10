;; faraday.harness.stream - the StreamEvent* narrow waist (contracts/SPEC.md
;; section 7). The chat loop emits stream-events for the live turn (streamed
;; thinking, live tool stdout, tool-call dispatch, completion, error) and
;; transcript-entries for the persistent record (the tool-result that lands
;; when a tool finishes). One emission channel, two declared contracts, and one
;; pure fold the TUI, the web console and the summarizer share: the loop never
;; touches a client's display state directly.
(ns faraday.harness.stream
  (:require [clojure.string :as str]
            [faraday.contracts :as contracts]))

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

(defn event
  "Build and pin a stream-event record against contracts/stream-event, so a
  malformed event is refused at the producer boundary rather than at a client.
  kind is one of \"text-chunk\" \"thinking-chunk\" \"completion\" \"tool-call\"
  \"error\"."
  [kind & {:keys [text tool-call error]}]
  (contracts/decode!
   :stream-event
   (cond-> {:v 1 :kind kind}
     (some? text) (assoc :text text)
     (some? tool-call) (assoc :tool-call tool-call)
     (some? error) (assoc :error error))))

(defn thinking-chunk
  "A streamed reasoning delta: text is the running thinking text so far, or an
  empty string to clear the live thinking widget."
  [text]
  (event "thinking-chunk" :text (str text)))

(defn answer-chunk
  "A streamed answer delta: text is the running answer text so far, or an empty
  string to clear the live answer. Reasoning and answer are separate channels,
  so a finished thought stays on screen while the answer streams over it."
  [text]
  (event "answer-chunk" :text (str text)))

(defn text-chunk
  "A line of live tool stdout/stderr."
  [text]
  (event "text-chunk" :text (str text)))

(defn completion
  "A finished answer (or an assistant note like Stopped.) carried as the final
  message text."
  [text]
  (event "completion" :text (str text)))

(defn tool-call-event
  "A tool call dispatched this turn. name must have no whitespace; args is the
  tool argument map; display-as is an optional human summary."
  [name args & [display-as]]
  (event "tool-call"
         :tool-call (cond-> {:name name :args args}
                      display-as (assoc :display-as display-as))))

(defn error-event
  "A turn error: message is the human message, code an optional stable code."
  [message & [code]]
  (event "error"
         :error (cond-> {:message (str message)}
                  code (assoc :code code))))

(defn delta-events
  "One transport delta as the stream-events the live render understands. The
  delta is the running accumulator {:reasoning .. :content ..}: each channel
  becomes its own event, and a channel is emitted only while it carries text, so
  the first answer delta does not wipe the finished thought. A nil or empty delta
  is the clear: both live regions reset, which is what a retry or an escalation
  wants before it starts over."
  [d]
  (let [r (str (:reasoning d))
        c (str (:content d))]
    (if (and (empty? r) (empty? c))
      [(thinking-chunk "") (answer-chunk "")]
      (vec (concat (when (seq r) [(thinking-chunk r)])
                   (when (seq c) [(answer-chunk c)]))))))

(defn fold-event
  "Pure reducer: fold one stream-event into the client render state
  {:messages .. :thinking .. :answer .. :eval .. :error ..}. Unknown kinds are
  ignored (SPEC: clients render the variants they understand and ignore the
  rest)."
  [state {:keys [kind text tool-call error]}]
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

    state))

(defn fold-entry
  "Pure reducer: fold one transcript-entry (contracts/SPEC.md section 8) into
  the render state. A tool-result also clears the live :eval - its stream has
  landed as the persistent record."
  [state entry]
  (cond-> (update state :messages conj entry)
    (= :tool-result (:role entry)) (assoc :eval nil)))

(defn fold
  "Pure reducer over one emitted item: a stream-event (has :kind) or a
  transcript-entry (has :role)."
  [state item]
  (if (:kind item)
    (fold-event state item)
    (fold-entry state item)))
