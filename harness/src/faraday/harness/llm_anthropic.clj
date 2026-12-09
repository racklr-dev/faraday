;; faraday.harness.llm-anthropic — the Anthropic Messages API dialect, as pure
;; data transforms. faraday.harness.llm owns the transport (curl) and the
;; shared contract (the stream accumulator, the action map, the billing shape);
;; this ns owns everything that differs on the wire: the request body (system
;; hoisted to a top-level field, max_tokens required, tools as input_schema),
;; the auth headers (x-api-key + a pinned anthropic-version, not a bearer),
;; the typed SSE event fold (message_start / content_block_* / message_delta /
;; message_stop — there is no [DONE] marker), and the response -> action half
;; (tool_use blocks, or text through the shared EDN/markup parser). The wire
;; references are nodecode's src/engine/providers/anthropic.lisp and
;; litellm-clj's src/litellm/providers/anthropic.clj; their thinking blocks,
;; cache breakpoints and adaptive effort are deliberately out of scope for this
;; first cut.
(ns faraday.harness.llm-anthropic
  (:require [clojure.string :as str]))

(def anthropic-version
  "The anthropic-version header value every request carries."
  "2023-06-01")

(def default-max-tokens
  "The max_tokens sent when a cfg carries none: the Messages API requires the
  field on every request."
  8192)

(defn anthropic?
  "True when cfg selects the Anthropic dialect (:provider-type \"anthropic\").
  Anything else — including a cfg with no :provider-type — is the OpenAI
  chat/completions wire faraday has always spoken."
  [cfg]
  (= "anthropic" (:provider-type cfg)))

(defn url
  "The Messages endpoint for a cfg: its :base-url plus /messages."
  [cfg]
  (str (:base-url cfg) "/messages"))

(defn headers
  "The curl -H args for the Messages API: x-api-key auth (not a bearer) and
  the pinned API version."
  [cfg]
  ["-H" (str "x-api-key: " (:api-key cfg))
   "-H" (str "anthropic-version: " anthropic-version)
   "-H" "Content-Type: application/json"])

(defn messages->anthropic
  "OpenAI chat messages -> {:system :messages}: system turns hoisted to one
  top-level system string, user/assistant turns passed through as strings.
  faraday's transcript is flat (a tool call rides as EDN text in an assistant
  turn, a tool result as a user turn), so there are no tool-role messages to
  convert. Unknown roles are dropped."
  [messages]
  {:system (not-empty (str/join (str \newline \newline)
                                (keep (fn [m]
                                        (when (= "system" (:role m))
                                          (str (:content m))))
                                      messages)))
   :messages (vec (keep (fn [{:keys [role content]}]
                          (when-let [r ({"user" "user" "assistant" "assistant"} role)]
                            {:role r :content (str (or content ""))}))
                        messages))})

(defn tools->anthropic
  "OpenAI function tools -> Anthropic tools: {:type \"function\" :function
  {:name .. :description .. :parameters ..}} becomes {:name .. :description ..
  :input_schema ..}. Reads keyword and string keys alike (cfg tools arrive as
  keyword-keyed EDN from harness/tools, but a settings-sourced cfg could carry
  JSON string keys). An Anthropic-shaped tool passes through."
  [tools]
  (vec (keep (fn [t]
               (let [f (or (:function t) (get t "function"))
                     name (or (:name t) (:name f) (get t "name") (get f "name"))
                     desc (or (:description t) (:description f)
                              (get t "description") (get f "description"))
                     params (or (:parameters t) (:parameters f)
                                (get t "parameters") (get f "parameters")
                                (get t "input_schema") (get f "input_schema"))]
                 (when (seq name)
                   (cond-> {:name (str name)}
                     desc (assoc :description (str desc))
                     params (assoc :input_schema params)))))
             tools)))

(defn tool-choice->anthropic
  "An OpenAI tool_choice (\"auto\"/\"required\"/\"none\", or a {\":function
  {:name ..}} map) -> the Anthropic tool_choice block: auto/any/none, or a
  named tool. nil stays nil (the caller falls back to auto)."
  [tc]
  (cond
    (nil? tc) nil
    (= "auto" tc) {:type "auto"}
    (= "required" tc) {:type "any"}
    (= "none" tc) {:type "none"}
    (map? tc) (when-let [n (or (:name tc)
                               (get-in tc [:function :name])
                               (get-in tc ["function" "name"]))]
                {:type "tool" :name (str n)})
    :else nil))

(defn request-body
  "The Messages API JSON body for cfg+messages: model, the required
  max_tokens, hoisted system, converted messages, converted tools +
  tool_choice. Temperature passes through when the cfg carries one (the API
  rejects temperature and top_p together; faraday sends only temperature). No
  :effort — that is DeepSeek's knob; Anthropic's thinking budget is out of
  scope for this first cut."
  [cfg messages]
  (let [{:keys [system messages]} (messages->anthropic messages)
        tools (tools->anthropic (:tools cfg))]
    (cond-> {:model (:model cfg)
             :max_tokens (or (:max-tokens cfg) default-max-tokens)
             :messages messages}
      system (assoc :system system)
      (seq tools) (assoc :tools tools
                         :tool_choice (or (tool-choice->anthropic
                                           (or (:tool-choice cfg) "auto"))
                                          {:type "auto"}))
      (:temperature cfg) (assoc :temperature (:temperature cfg))
      (:stream cfg) (assoc :stream true))))

(defn stop-reason->finish
  "An Anthropic stop_reason in the chat finish_reason vocabulary — the mapping
  nodecode's anthropic lane uses: end_turn and stop_sequence are stop, tool_use
  is tool_calls, max_tokens is length. An unknown reason passes through."
  [sr]
  ({"end_turn" "stop"
    "stop_sequence" "stop"
    "tool_use" "tool_calls"
    "max_tokens" "length"}
   sr
   sr))

(defn fold-event
  "Pure one-event fold of the Anthropic SSE stream into faraday's stream
  accumulator — the same shape fold-stream-chunk fills, so stream-acc->response
  and resp->result cannot drift between dialects: text_delta appends :content,
  thinking_delta appends :reasoning, content_block_start seeds a tool_use
  entry, input_json_delta appends its arguments, message_start / message_delta
  usage merges raw (the input side arrives on message_start, the output side on
  message_delta, and the merge keeps both), and message_delta's stop_reason
  maps to the chat finish vocabulary. :usage stays in Anthropic's own
  spellings — `usage` normalizes it once, on the way out."
  [acc chunk]
  (let [t (:type chunk)]
    (cond
      (= "message_start" t)
      (let [u (get-in chunk [:message :usage])]
        (cond-> acc u (update :usage merge u)))

      (= "content_block_start" t)
      (let [b (:content_block chunk)
            i (:index chunk)]
        (cond-> acc
          (and (= "tool_use" (:type b)) (integer? i))
          (update :tool-calls assoc i {:name (str (or (:name b) ""))
                                       :arguments ""})))

      (= "content_block_delta" t)
      (let [d (:delta chunk)]
        (cond
          (= "text_delta" (:type d))
          (update acc :content str (or (:text d) ""))

          (= "thinking_delta" (:type d))
          (update acc :reasoning str (or (:thinking d) ""))

          (= "input_json_delta" (:type d))
          (let [i (:index chunk)
                pj (or (:partial_json d) "")]
            (update acc :tool-calls
                    (fn [tcs]
                      (update tcs i
                              (fn [tc]
                                (update (or tc {:name "" :arguments ""})
                                        :arguments str pj))))))
          :else acc))

      (= "message_delta" t)
      (let [u (:usage chunk)
            sr (get-in chunk [:delta :stop_reason])]
        (cond-> acc
          u (update :usage merge u)
          sr (assoc :finish_reason (stop-reason->finish sr))))

      ;; message_stop carries no data faraday needs — the stream loop finishes
      ;; on it directly. ping / error events fold to nothing.
      :else acc)))

(defn delta?
  "True when an Anthropic event carries a delta the chat UI renders live: a
  content_block_delta with text or thinking content (the tool-argument deltas
  are not rendered)."
  [chunk]
  (and (= "content_block_delta" (:type chunk))
       (contains? #{"text_delta" "thinking_delta"} (get-in chunk [:delta :type]))))

(defn usage
  "Anthropic usage -> faraday's billing shape. Anthropic's input_tokens
  already exclude cache reads (the API's own invariant), so :prompt_tokens is
  the uncached prompt and no subtraction is needed; cache_read/cache_creation
  map to the cached/cache-write fields the billing tail keeps. nil when the
  response carried no usage map."
  [resp]
  (when-let [u (:usage resp)]
    (when (map? u)
      (let [p (:input_tokens u)
            c (:output_tokens u)]
        (when (or (integer? p) (integer? c))
          (cond-> {}
            (integer? p) (assoc :prompt_tokens p)
            (integer? c) (assoc :completion_tokens c)
            (and (integer? p) (integer? c))
            (assoc :total_tokens (+ p c))
            (integer? (:cache_read_input_tokens u))
            (assoc :cached-input-tokens (:cache_read_input_tokens u))
            (integer? (:cache_creation_input_tokens u))
            (assoc :cache-write-tokens (:cache_creation_input_tokens u))))))))

(defn text
  "The text blocks of a Messages response, joined; nil when there are none."
  [resp]
  (not-empty (str/join \newline
                       (keep (fn [b]
                               (when (and (= "text" (:type b)) (seq (:text b)))
                                 (:text b)))
                             (:content resp)))))

(defn tool-uses
  "The tool_use blocks of a Messages response as {:name :args} calls — the
  input map is the args (Anthropic sends it already parsed, unlike OpenAI's
  JSON string)."
  [resp]
  (vec (keep (fn [b]
               (when (= "tool_use" (:type b))
                 {:name (str (:name b))
                  :args (or (:input b) {})}))
             (:content resp))))

(defn resp->action
  "The action a Messages response carries: tool_use blocks become
  {:tool-call}/{:tool-calls}; otherwise the text blocks run through
  text->action (faraday's EDN/markup parser). nil when the response carries
  neither."
  [resp text->action]
  (let [tus (tool-uses resp)]
    (cond
      (seq tus) (if (= 1 (count tus))
                  {:tool-call (first tus)}
                  {:tool-calls tus})
      :else (when-let [t (text resp)]
              (let [a (try (text->action t) (catch Exception _ nil))]
                (or a t))))))
