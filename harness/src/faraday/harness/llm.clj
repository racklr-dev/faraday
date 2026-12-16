;; faraday.harness.llm — a shared OpenAI-completions provider for the harness.
;; One transport for chat, the model-proposer, and the agent loop's model step:
;; curl (jolt is a native Chez binary — no JVM TLS), a chat/completions POST,
;; and EDN-parsing of the assistant content into an action map. The :http fn
;; is the test seam everywhere, so tests never hit the network.
(ns faraday.harness.llm
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [faraday.harness :as h]
            [faraday.calculus.budget :as ctx]
            [faraday.harness.llm-anthropic :as la]
            [faraday.harness.models :as lm]))

(def default-system
  "You are faraday's agent loop. Decide the next action.")

(defn effort-level
  "DeepSeek's effort knob, mapped from faraday's :reasoning role field.
  Returns nil for anything that is not a supported level, so a role without an
  explicit reasoning uses the provider default (high)."
  [reasoning]
  (let [lvl (if (keyword? reasoning) (name reasoning) (str reasoning))]
    (when (contains? #{"low" "high" "max"} lvl) lvl)))

(defn request-body
  "The chat/completions JSON body for cfg+messages. cfg's :reasoning
  (low/high/max) becomes the DeepSeek :effort field; cfg's :tools becomes the
  native function-calling tools array (with :tool-choice)."
  [cfg messages]
  (let [effort (effort-level (:reasoning cfg))
        tools (:tools cfg)]
    (cond-> {:model (:model cfg)
             :messages messages
             :temperature (or (:temperature cfg) 0)}
      effort (assoc :effort effort)
      (:max-tokens cfg) (assoc :max_tokens (:max-tokens cfg))
      (:logprobs cfg) (assoc :logprobs true :top_logprobs (or (:top-logprobs cfg) 20))
      (:stream cfg) (assoc :stream true)
      tools (assoc :tools tools :tool-choice (or (:tool-choice cfg) "auto")))))

(defn request-body-for
  "The JSON body for a cfg's dialect: the Anthropic Messages body or the
  OpenAI chat/completions body. Every transport goes through here, so the
  dialect choice is made in exactly one place."
  [cfg messages]
  (if (la/anthropic? cfg)
    (la/request-body cfg messages)
    (request-body cfg messages)))

(defn- dialect-wire
  "The endpoint URL and curl -H args for a cfg's dialect: OpenAI bearer to
  /chat/completions (no Authorization header at all when the cfg carries no
  key — local vllm/llama.cpp servers run keyless); Anthropic x-api-key +
  pinned version to /messages."
  [cfg]
  (if (la/anthropic? cfg)
    {:url (la/url cfg) :headers (la/headers cfg)}
    {:url (str (:base-url cfg) "/chat/completions")
     :headers (if (seq (str (:api-key cfg)))
                ["-H" "Content-Type: application/json"
                 "-H" (str "Authorization: Bearer " (:api-key cfg))]
                ["-H" "Content-Type: application/json"])}))

(declare curl-http content->action)

(defn- reported-count
  "The count a provider actually reported across several dialect spellings: the
  first positive integer, else the first reported zero, else nil. A relay that
  emits both dialects and zeroes the unused one must not make the real count
  vanish (nodecode REPORTED-COUNT)."
  [& values]
  (or (some #(when (and (integer? %) (pos? %)) %) values)
      (some #(when (integer? %) %) values)))

(defn cache-usage
  "The cache + reasoning fields nodecode's apply-chat-usage keeps, read from a
  chat/completions :usage map: :cached-input-tokens (cache read),
  :cache-write-tokens (cache creation input), :cache-write-5m-tokens,
  :cache-write-1h-tokens, :reasoning-tokens. Absent fields are omitted, so a
  provider that never reports cache yields {}. Reads both dialect spellings:
  cache_read_tokens, prompt_tokens_details.cached_tokens (OpenAI chat), and
  DeepSeek's prompt_cache_hit_tokens and Anthropic's cache_read_input_tokens,
  and the cache_creation_input_tokens /
  cache_write_tokens pair."
  [u]
  (when (map? u)
    (let [details (or (:prompt_tokens_details u) (:input_tokens_details u))
          creation (:cache_creation u)
          cached (reported-count (:cache_read_tokens u)
                                 (:cache_read_input_tokens u)
                                 (:prompt_cache_hit_tokens u)
                                 (get details :cached_tokens))
          write (reported-count (:cache_creation_input_tokens u)
                                (:cache_write_tokens u)
                                (get details :cache_write_tokens))
          five (reported-count (:cache_write_5m_tokens u)
                               (:cache_write_5_minute_tokens u)
                               (get creation :ephemeral_5m_input_tokens))
          one (reported-count (:cache_write_1h_tokens u)
                              (:cache_write_1_hour_tokens u)
                              (get creation :ephemeral_1h_input_tokens))
          reasoning (reported-count (get-in u [:completion_tokens_details :reasoning_tokens])
                                    (get-in u [:output_tokens_details :reasoning_tokens]))]
      (cond-> {}
        cached (assoc :cached-input-tokens cached)
        write (assoc :cache-write-tokens write)
        five (assoc :cache-write-5m-tokens five)
        one (assoc :cache-write-1h-tokens one)
        reasoning (assoc :reasoning-tokens reasoning)))))

(defn uncached-prompt-tokens
  "Prompt tokens billed at the full input rate: prompt_tokens minus the
  cache-read share (OpenAI chat dialect; Anthropic already excludes it, so a
  usage map without :cached-input-tokens returns prompt_tokens unchanged)."
  [usage]
  (when-let [p (:prompt_tokens usage)]
    (max 0 (- p (or (:cached-input-tokens usage) 0)))))

(defn response-usage
  "Token usage from a parsed chat/completions response: the three billing
  fields {:prompt_tokens .. :completion_tokens .. :total_tokens ..}, plus the
  cache/reasoning split cache-usage reads when the provider reported it. nil
  when the provider omitted :usage."
  [resp]
  (when-let [u (:usage resp)]
    (when (map? u)
      (not-empty
       (merge (select-keys u [:prompt_tokens :completion_tokens :total_tokens])
              (cache-usage u))))))

(defn fold-stream-chunk
  "Pure one-chunk fold of the streaming reassembly, extracted so property tests
  can pin the contract without curl. acc has :content and :reasoning as strings
  (starting empty), :tool-calls as a map, and :usage/:finish_reason as nil;
  Content and reasoning deltas append in arrival order; tool_calls merge by
  :index (later :arguments append, a missing :name keeps the first-seen name);
  :usage and :finish_reason keep the last non-nil value the provider sent."
  [acc chunk]
  (let [delta (get-in chunk [:choices 0 :delta])]
    (cond-> acc
      (:usage chunk) (assoc :usage (:usage chunk))
      (get-in chunk [:choices 0 :finish_reason])
      (assoc :finish_reason (get-in chunk [:choices 0 :finish_reason]))
      (:content delta) (update :content str (:content delta))
      (:reasoning_content delta) (update :reasoning str (:reasoning_content delta))
      (:tool_calls delta)
      (update :tool-calls
              (fn [tcs]
                (reduce (fn [m tc]
                          (let [i (:index tc)
                                f (:function tc)
                                cur (get m i {:name "" :arguments ""})]
                            (assoc m i
                                   {:name (if (str/blank? (:name cur))
                                            (or (:name f) "")
                                            (:name cur))
                                    :arguments (str (:arguments cur) (or (:arguments f) ""))})))
                        tcs
                        (:tool_calls delta)))))))

(defn stream-acc->response
  "The response map stream-http returns (the shape resp->result reads), rebuilt
  from the pure fold accumulator, so streamed and un-streamed results share one
  shape and cannot drift."
  [{:keys [content reasoning tool-calls usage finish_reason]}]
  {:choices [{:index 0
              :message {:role "assistant"
                        :content content
                        :reasoning_content reasoning
                        :tool_calls (when (seq tool-calls)
                                      (mapv (fn [[i {:keys [name arguments]}]]
                                              {:index i
                                               :function {:name name :arguments arguments}})
                                            (sort-by key tool-calls)))}
              :finish_reason finish_reason}]
   :usage usage})

(defn curl-http-status
  "The HTTP status curl -f reports in its error line (e.g. 402 in \"curl: (22)
  The requested URL returned error: 402\"), or nil. Shared by both transports."
  [s]
  (some-> (re-find #"(?:returned error:|code:)\s+(\d{3})" (str s))
          second
          (Integer/parseInt)))

(def ^:private status-hints
  "One-line human diagnosis per HTTP status, so a faulted turn says what to do
  (402 = out of credit) instead of a bare curl exit code."
  {401 "authentication failed — check the API key"
   402 "payment required — the provider account is out of credit/billing"
   403 "forbidden — the key lacks access to this model"
   404 "not found — check the base URL and model name"
   408 "request timeout — provider took too long"
   429 "rate limited — wait for the quota window to reset"
   500 "provider error — retry"
   502 "provider error — retry"
   503 "provider unavailable — retry"})

(defn llm-stream-fault
  "The ex-info thrown when curl exits non-2xx on a chat/completions call:
  attaches the parsed :status and its hint to both data and message. msg is
  the transport's base message (stream vs plain)."
  [msg exit out]
  (let [status (curl-http-status out)
        hint (get status-hints status)
        msg (cond-> msg
              status (str " (HTTP " status ")")
              hint (str " — " hint))]
    (ex-info msg (cond-> {:exit exit :out (str/trim (str out))}
                   status (assoc :status status)))))

(defn- stream-http
  "Stream chat/completions over curl --no-buffer -N, reading SSE data: lines on
  a daemon thread. Folds each chunk through fold-stream-chunk (content, reasoning,
  tool_calls, usage, finish_reason) and calls (on-delta {:reasoning .. :content
  ..}) per delta-carrying frame, then returns stream-acc->response. A final
  frame that carries both content and finish_reason keeps its content (the fold
  runs before finish!), and a torn last frame is flushed at EOF."
  [cfg messages on-delta & [interrupt]]
  (let [body (json/write-str (assoc (request-body-for cfg messages) :stream true))
        {:keys [url headers]} (dialect-wire cfg)
        fold (if (la/anthropic? cfg) la/fold-event fold-stream-chunk)
        pb (doto (ProcessBuilder.
                  (java.util.ArrayList.
                   (vec (concat ["curl" "-fsS" "-m" "300" "-N" url]
                                                headers
                                                ["--data-binary" "@-"]))))
             (.redirectErrorStream true))
        p (.start pb)
        result (promise)
        acc* (atom {:content "" :reasoning "" :tool-calls {} :usage nil :finish_reason nil})
        err* (StringBuilder.)
        reader-ex* (atom nil)
        done? (atom false)
        finish! (fn [stop-curl?]
                  (when (compare-and-set! done? false true)
                    (when stop-curl?
                      (try (.destroy p) (catch Exception _ nil)))
                    (deliver result (stream-acc->response @acc*))))]
    ;; write the request body over stdin (not argv) so a large transcript can't
    ;; exceed ARG_MAX and fail the curl spawn with E2BIG
    (with-open [w (java.io.OutputStreamWriter. (.getOutputStream p))]
      (.write w body))
    (let [t (Thread.
             (fn []
               (try
                 (with-open [rdr (java.io.BufferedReader.
                                  (java.io.InputStreamReader. (.getInputStream p)))]
                   (loop []
                     (when-let [line (.readLine rdr)]
                       (let [line (str/trim line)]
                         (if (str/starts-with? line "data:")
                           (let [payload (str/trim (subs line 5))]
                             (cond (= "[DONE]" payload) (finish! true) (seq payload)
                               (let [chunk (json/read-str payload :key-fn keyword)
                                     acc (swap! acc* fold chunk)]
                                 (when (or (get-in chunk [:choices 0 :delta]) (and (la/anthropic? cfg) (la/delta? chunk)))
                                   (when on-delta
                                     (try
                                       (on-delta {:reasoning (:reasoning acc)
                                                  :content (:content acc)})
                                       ;; a rendering hiccup must not kill the
                                       ;; stream read and turn a good response
                                       ;; into a spurious "no response"
                                       (catch Throwable _ nil))))
                                 (when (or (:finish_reason acc) (= "message_stop" (:type chunk)))
                                   (finish! true)))))
                           ;; curl -f puts its HTTP error and the server's error
                           ;; body on this same stream (not "data:" lines); keep a
                           ;; bounded tail so the thrown ex-info can say WHY.
                           (when (seq line)
                             (when (< (.length err*) 4000)
                               (.append err* line)
                               (.append err* "\n")))))
                       (recur))))
                 (deliver result (stream-acc->response @acc*))
                 (catch Throwable e
                   (reset! reader-ex* e)
                   (deliver result nil)))))]
      (.setDaemon t true)
      (.start t))
    (let [interrupt-fn (fn []
                         (when (and interrupt @interrupt)
                           (when-not @done? (.destroyForcibly p))))
          exited? (if interrupt
                    (loop [deadline (+ (System/currentTimeMillis) 300000)]
                      (cond
                        (and interrupt @interrupt)
                        (do (interrupt-fn) false)

                        (.waitFor p 100 java.util.concurrent.TimeUnit/MILLISECONDS)
                        true

                        (> (System/currentTimeMillis) deadline)
                        (do (.destroyForcibly p) false)

                        :else
                        (recur deadline)))
                    (.waitFor p 300 java.util.concurrent.TimeUnit/SECONDS))
          _ (when-not exited? (.destroyForcibly p))
          resp (deref result 30000 ::stream-timeout)
          exit (when exited? (.exitValue p))]
      (cond
        ;; curl -f saw a non-2xx: its status line and error body landed on the
        ;; shared stream, so say WHY before anything else.
        (and exited? (not @done?) (not= 0 exit))
        (throw (llm-stream-fault "llm chat/completions stream failed" exit err*))

        ;; a delivered response wins even if the reader thread later tripped
        ;; (it can only trip after finish! has already delivered).
        (and (some? resp) (not= ::stream-timeout resp))
        resp

        ;; the reader thread threw before delivering (bad JSON line, closed
        ;; stream, ...): surface the real cause instead of a blank response.
        @reader-ex*
        (throw (ex-info "llm stream reader failed"
                        {:exit exit
                         :out (str/trim (str err*))
                         :reader-error (ex-message @reader-ex*)
                         :content-so-far (str (:content @acc*))}
                        @reader-ex*))

        ;; nothing delivered within the drain window.
        (= ::stream-timeout resp)
        (throw (ex-info "llm stream timed out waiting for a response"
                        {:exit exit :done? @done?
                         :out (str/trim (str err*))
                         :content-so-far (str (:content @acc*))}))

        :else
        (throw (ex-info "llm stream produced no response"
                        {:exit exit :done? @done?
                         :out (str/trim (str err*))
                         :content-so-far (str (:content @acc*))}))))))

(defn- openai-resp->au
  "The {:action :usage} half of a chat/completions response: native tool_calls
  or parsed content, with the provider's usage map — resp->result's OpenAI
  dialect, extracted so both dialects share one billing tail."
  [resp]
  (let [msg (get-in resp [:choices 0 :message])
        tcs (seq (:tool_calls msg))
        action (cond
                 tcs
                 (let [calls (mapv (fn [tc]
                                     (let [nm (get-in tc [:function :name])
                                           args (try (json/read-str (get-in tc [:function :arguments]) :key-fn keyword)
                                                     (catch Exception _ {}))]
                                       (if (and (contains? #{"tool_call" "tool-call"} (str nm))
                                                (map? args)
                                                (or (contains? args :name) (contains? args :tool)))
                                         {:name (str (or (:name args) (:tool args)))
                                          :args (or (:args args) (:arguments args) {})}
                                         {:name nm :args args})))
                                   tcs)]
                   (if (= 1 (count calls)) {:tool-call (first calls)} {:tool-calls calls}))

                 (seq (:content msg))
                 (let [c (:content msg)
                       a (try (content->action c) (catch Exception _ nil))]
                   (or a c))

                 :else nil)
        usage (response-usage resp)]
    {:action action :usage usage}))

(defn resp->result
  "The response -> {:action :usage} half of a completion, extracted pure so a
  streaming transport can reassemble the same response map and call it —
  streamed and un-streamed results then cannot drift."
  [cfg messages resp]
  (let [{:keys [action usage]} (if (la/anthropic? cfg)
                                 {:action (if (seq (:content resp))
                                            (la/resp->action resp content->action)
                                            (:action (openai-resp->au resp)))
                                  :usage (la/usage resp)}
                                 (openai-resp->au resp))]
    (when-let [measured (:prompt_tokens usage)]
      (ctx/observe-context-estimate!
       (:provider cfg) (:model cfg)
       (ctx/estimate-messages-tokens messages) measured)
      (ctx/observe-context-floor! (:provider cfg) (:model cfg) measured))
    {:action action :usage usage}))

(defn completion->result
  "Call chat/completions with cfg (which may carry :tools) and return
  {:action .. :usage ..}. When cfg :stream is true and on-delta is given, uses
  stream-http and calls (on-delta {:reasoning .. :content ..}) per SSE delta;
  otherwise the plain curl transport. Either way the response runs through
  resp->result."
  ([cfg messages] (completion->result cfg messages nil nil))
  ([cfg messages on-delta] (completion->result cfg messages on-delta nil))
  ([cfg messages on-delta interrupt]
   (let [resp (if (and on-delta (:stream cfg))
                (if interrupt
                  (stream-http cfg messages on-delta interrupt)
                  (stream-http cfg messages on-delta))
                (if interrupt
                  (json/read-str (curl-http cfg messages interrupt) :key-fn keyword)
                  (json/read-str (curl-http cfg messages) :key-fn keyword)))]
     (resp->result cfg messages resp))))

(defn completion->action
  "The action half of completion->result (the historical contract: callers that
  do not track usage keep the same return value)."
  [cfg messages]
  (:action (completion->result cfg messages)))

(defn add-usage
  "Accumulate one response's :usage into a running token total. Returns a map
  with :prompt_tokens/:completion_tokens/:total_tokens summed, and :requests
  incremented even when `usage` is nil (a billed call with no usage data still
  counts as a request)."
  [total usage]
  (merge-with + (assoc total :requests (inc (or (:requests total) 0)))
              (or usage {})))

(defn curl-http
  "The real transport: POST chat/completions over curl. cfg is {:base-url
  :api-key :model :temperature :reasoning}. Returns the raw response body
  string; throws on a non-zero curl exit or timeout. The Authorization header
  never appears in the error."
  [cfg messages & [interrupt]]
  (let [body (json/write-str (request-body-for cfg messages))
        {:keys [url headers]} (dialect-wire cfg)
        argv (vec (concat ["curl" "-fsS" "-m" "120" url]
                           headers
                           ["--data-binary" "@-"]))
        r (if interrupt
            (h/run-command-interruptible argv 120000 interrupt :input body)
            (h/run-command argv 120000 :input body))]
    (when (or (:timeout? r) (not= 0 (:exit r)))
      (throw (llm-stream-fault "llm chat/completions failed"
                               (or (:exit r) 0) (:out r))))
    (:out r)))

(defn curl-get-url
  "GET a URL over curl — the /models discovery seam. Returns the body string;
  throws on a non-zero curl exit or timeout, like curl-http. Bearer headers
  ride along when the caller passes them (a keyed local relay)."
  [url & [headers]]
  (let [argv (vec (concat ["curl" "-fsS" "-m" "10" url] (or headers [])))
        r (h/run-command argv 10000)]
    (when (or (:timeout? r) (not= 0 (:exit r)))
      (throw (ex-info (str "GET " url " failed (curl exit " (or (:exit r) 0) ")") {})))
    (:out r)))

(defn local-models
  "The model ids a running OpenAI-compatible server serves at its /models
  endpoint — vllm, llama.cpp, strata on ROCm, e.g. qwen4-35b-a3b at
  http://localhost:8000/v1. Sorted and deduplicated; [] when the server
  reports nothing."
  [cfg]
  (let [url (str (:base-url cfg) "/models")
        headers (when (seq (str (:api-key cfg)))
                  ["-H" (str "Authorization: Bearer " (:api-key cfg))])]
    (lm/models-from-body (curl-get-url url headers))))

(defn ensure-model
  "A :local (loopback) provider with no model discovers the first served model
  from its /models endpoint, so `faraday chat --provider local` just works
  against a running server. Fails loudly — a clear error, never a silent fall
  back to a cloud model — when the server is down or serves nothing."
  [cfg]
  (if (or (:model cfg) (not (lm/local-endpoint? cfg)))
    cfg
    (let [ms (try (local-models cfg)
                  (catch Exception e
                    (throw (ex-info (str "no models served at " (:base-url cfg)
                                         " — is vllm/llama.cpp running? ("
                                         (ex-message e) ")") {}))))]
      (if-let [m (first ms)]
        (assoc cfg :model m)
        (throw (ex-info (str "the server at " (:base-url cfg)
                             " serves no models — pass --model <id>") {}))))))

(defn strip-fences [s]
  (-> (str/trim (str s))
      (str/replace #"^```[a-zA-Z0-9_-]*\s*\n" "")
      (str/replace #"\n```\s*$" "")
      str/trim))

(defn- dsml-param-value
  "Read a DSML parameter body as EDN; falls back to the raw string when it is
  not EDN (plain text args)."
  [s]
  (let [s (str/trim s)]
    (try (edn/read-string s) (catch Exception _ s))))

(defn- markup-tool-calls
  "Parse tool calls emitted as XML-ish markup into [{:name :args} ...]. Both
  DeepSeek DSML (<｜DSML｜ invoke ...>) and OpenAI-style XML (<invoke ...> /
  <parameter ...>) share the invoke/parameter structure and differ only in the
  DSML tag prefix. Handles self-closing <invoke name=\"x\" />, open invoke blocks
  with nested <parameter name=\"k\">v</parameter> children, and extra attributes
  on either tag (e.g. string=\"true\")."
  [content]
  (let [self-re #"<\s*(?:｜DSML｜\s*)?invoke\s+name=\"([^\"]+)\"[^>]*/>"
        open-re #"(?s)<\s*(?:｜DSML｜\s*)?invoke\s+name=\"([^\"]+)\"[^>]*>(.*?)</\s*(?:｜DSML｜\s*)?invoke\s*>"
        param-re #"(?s)<\s*(?:｜DSML｜\s*)?parameter\s+name=\"([^\"]+)\"[^>]*>(.*?)</\s*(?:｜DSML｜\s*)?parameter\s*"
        selfs (map (fn [[_ n]] {:name n :args {}}) (re-seq self-re content))
        opens (map (fn [[_ n body]]
                     {:name n
                      :args (into {} (map (fn [[_ k v]] [(keyword k) (dsml-param-value v)])
                                          (re-seq param-re body)))})
                   (re-seq open-re content))]
    (vec (concat selfs opens))))

(defn- tool-name
  "A tool name as a string, from a keyword/string/symbol."
  [v]
  (when v (if (keyword? v) (name v) (str v))))

(defn- normalize-tool-call
  "Coerce one tool-call spec (canonical {:name :args}, a bare name string, or
  the lenient {:tool ..} / {:tool-call \"name\"} shapes) into {:name :args}."
  [x]
  (cond
    (or (string? x) (keyword? x))
    {:name (tool-name x) :args {}}

    (map? x)
    (let [bare (when (= 1 (count x)) (first x))
          name (tool-name (or (:name x)
                              (:tool x)
                              (when (or (string? (:tool-call x)) (keyword? (:tool-call x)))
                                (:tool-call x))
                              (when (and bare (map? (val bare))) (key bare))))
          args (or (:args x) (:arguments x)
                   (when (and bare (map? (val bare))) (val bare))
                   {})]
      (if (and (#{"tool_call" "tool-call"} (str name))
               (map? args)
               (or (:name args) (:tool args)))
        (normalize-tool-call args)
        (when name {:name name :args (if (map? args) args {})})))))

(defn- normalize-action
  "Coerce a parsed EDN map into the canonical action contract: {:tool-call ..}
  for one call, {:tool-calls [..]} for several, or {:done ..}. Also accepts a
  bare tool-name key whose value is the args map ({:run_shell {:argv [...]}}).
  Returns nil for a map that is not an action."
  [a]
  (when (map? a)
    (cond
      (:done a) {:done (:done a)}
      (or (:tool-calls a) (:tool_calls a))
      (let [tcs (or (:tool-calls a) (:tool_calls a))
            tcs (if (map? tcs) [tcs] tcs)]
        {:tool-calls (vec (keep normalize-tool-call tcs))})
      (or (:tool-call a) (:tool_call a))
      (when-let [tc (normalize-tool-call (or (:tool-call a) (:tool_call a)))] {:tool-call tc})
      (:tool a) (when-let [tc (normalize-tool-call {:name (:tool a) :args (:args a)})] {:tool-call tc})
      :else
      (when (= 1 (count a))
        (let [[k v] (first a)]
          (when (map? v)
            (when-let [tc (normalize-tool-call {:name k :args v})]
              {:tool-call tc})))))))

(defn- extract-edn
  "The EDN to read out of possibly-noisy content: the inside of an
  <edn>...</edn> block, else the first bare {...} map, else the content itself."
  [content]
  (or (when-let [m (re-find #"(?s)<edn>\s*(.*?)\s*</edn>" content)] (second m))
      (when-let [m (re-find #"(?s)\{.*\}" content)] m)
      content))

(defn- json->action
  "Parse a JSON object with string keys into the canonical action. Reasoning
  models (qwen et al) sometimes emit tool calls as JSON rather than EDN, and
  edn/read-string rejects the colon; this reads it with the JSON reader,
  keywordizes the keys, and normalizes through the same action contract as the
  EDN path. Returns nil when `s` is not a JSON object or is not an action."
  [s]
  (let [t (str/trim (str s))]
    (when (.startsWith t "{")
      (try (when-let [m (json/read-str t :key-fn keyword)]
             (when (map? m) (normalize-action m)))
           (catch Exception _ nil)))))

(defn- edn-or-json-action
  "The EDN action in `s`, falling back to a JSON object with string keys (the
  shape reasoning models emit tool calls in, which edn/read-string rejects on
  the colon). Throws the EDN reader's error when neither yields an action, so
  the caller repairs/escalates past it as before."
  [s]
  (try (normalize-action (edn/read-string s))
       (catch Exception e
         (or (json->action s) (throw e)))))

(defn content->action
  "Parse an assistant content string into a canonical action map. Accepts, in
  order: DeepSeek DSML (<｜DSML｜invoke ...>) or OpenAI-style XML
  (<invoke ...>/<parameter ...>), EDN inside <edn>...</edn> or a bare EDN map
  (possibly surrounded by prose), with lenient aliases {:tool name},
  {:tool-call name}, a bare tool-name key, and a bare name. Throws on blank or
  unreadable content, which faraday.agent.model treats as a failed call and
  repairs/escalates past."
  [content]
  (let [content (strip-fences content)]
    (when (str/blank? content)
      (throw (ex-info "llm returned empty content" {})))
    (or (when (or (str/includes? content "｜DSML｜")
                  (re-find #"<\s*invoke\b|<\s*parameter\b" content))
          (let [calls (markup-tool-calls content)]
            (when (seq calls)
              (if (= 1 (count calls))
                {:tool-call (first calls)}
                {:tool-calls calls}))))
        (edn-or-json-action (extract-edn content)))))

(defn request->messages
  "Turn a model-agent provider request {:role :context :guidance :system} into
  chat messages. A request that already carries :messages passes through.
  Otherwise: one system prompt (request :system, cfg :system/:prompt, or the
  default) plus one user message carrying the turn context and any guidance."
  [request cfg]
  (if-let [msgs (:messages request)]
    msgs
    (let [system (or (:system request) (:system cfg) (:prompt cfg) default-system)
          ctx (:context request)
          guidance (:guidance request)]
      [{:role "system" :content system}
       {:role "user"
        :content (str "Turn context:\n" (pr-str ctx)
                      (when (seq guidance)
                        (str "\n\nGuidance: " guidance))
                      "\n\nRespond with exactly one EDN map: either "
                      "{:tool-call {:name .. :args {:argv [..]}}} or {:done ..}.")}])))

(defn provider
  "Build (fn [request] -> action-map) from a resolved provider cfg. Calls
  chat/completions and EDN-parses the assistant content into an action map.
  http is (fn [cfg messages] -> response-body-string); nil = curl. Throws on
  transport/model failure (faraday.agent.model catches that and repairs or
  escalates past the failed rung)."
  ([cfg] (provider cfg nil))
  ([cfg http]
   (let [http (or http curl-http)]
     (fn [request]
       ;; per-role overrides (a deep-thinker rung's :model/:reasoning/:temperature)
       (let [cfg (cond-> cfg
                   (:model request) (assoc :model (:model request))
                   (:temperature request) (assoc :temperature (:temperature request))
                   (:reasoning request) (assoc :reasoning (:reasoning request))
                   ;; per-request tool override: a paginated projection rides
                   ;; its read_page def here (request-body puts it on the wire)
                   (:tools request) (assoc :tools (:tools request)))
             messages (request->messages request cfg)
             body (http cfg messages)
             resp (json/read-str body :key-fn keyword)
             action (if (la/anthropic? cfg)
                      (let [a (la/resp->action resp content->action)]
                        (when-not a
                          (throw (ex-info "llm response had no content blocks"
                                          {:response resp})))
                        a)
                      (let [content (get-in resp [:choices 0 :message :content])]
                        (when-not content
                          (throw (ex-info "llm response had no choices[0].message.content"
                                          {:response resp})))
                        (content->action content)))]
             action)))))
