;; faraday.llm-anthropic-test — the Anthropic Messages dialect end to end:
;; request body, tool/tool-choice conversion, auth headers, the typed SSE
;; fold, usage normalization, resp->action/resp->result through both response
;; shapes (raw Messages + the assembled stream shape), the provider fn, the
;; built-in provider resolution, and the REAL curl transport against a local
;; SSE server (the wire headers and body are recorded, so the x-api-key auth,
;; the pinned version and the hoisted system are proven on the wire).
;; Hermetic except the localhost server. Run:
;;   cd harness && jolt run test/faraday/llm_anthropic_test.clj
(ns faraday.llm-anthropic-test
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [faraday.harness.config :as cfg]
            [faraday.harness.llm :as llm]
            [faraday.harness.llm-anthropic :as la]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def anth {:provider-type "anthropic"
           :base-url "https://api.anthropic.com/v1"
           :model "claude-sonnet-5"
           :api-key "test-key"})

(def msgs [{:role "system" :content "you are terse"}
           {:role "user" :content "hi"}])

(def empty-acc {:content "" :reasoning "" :tool-calls {}
                :usage nil :finish_reason nil})

;; -- request body -------------------------------------------------------------
(check "la/request-body hoists the system and requires max_tokens"
       {:model "claude-sonnet-5"
        :max_tokens 8192
        :system "you are terse"
        :messages [{:role "user" :content "hi"}]}
       (la/request-body anth msgs))

(check "llm/request-body-for dispatches to the Messages body"
       (la/request-body anth msgs)
       (llm/request-body-for anth msgs))

(check "llm/request-body-for keeps the OpenAI chat body"
       (llm/request-body {:model "m"} msgs)
       (llm/request-body-for {:model "m"} msgs))

(check "la/request-body carries tools + tool_choice when the cfg has them"
       {:model "claude-sonnet-5"
        :max_tokens 8192
        :messages [{:role "user" :content "hi"}]
        :tools [{:name "run_shell" :input_schema {:type "object"}}]
        :tool_choice {:type "auto"}}
       (la/request-body (assoc anth :tools [{:type "function"
                                             :function {:name "run_shell"
                                                        :parameters {:type "object"}}}])
                        [{:role "user" :content "hi"}]))

;; -- tools + tool choice -------------------------------------------------------
(check "tools->anthropic maps the function shape"
       [{:name "run_shell" :description "run a command" :input_schema {:type "object"}}]
       (la/tools->anthropic [{:type "function"
                              :function {:name "run_shell"
                                         :description "run a command"
                                         :parameters {:type "object"}}}]))

(check "tools->anthropic reads string keys too"
       [{:name "board" :input_schema {"type" "object"}}]
       (la/tools->anthropic [{"type" "function"
                              "function" {"name" "board"
                                          "parameters" {"type" "object"}}}]))

(check "tool-choice->anthropic maps the three strings"
       [{:type "auto"} {:type "any"} {:type "none"}]
       (mapv la/tool-choice->anthropic ["auto" "required" "none"]))

(check "tool-choice->anthropic names a tool"
       {:type "tool" :name "run_shell"}
       (la/tool-choice->anthropic {:type "function" :function {:name "run_shell"}}))

;; -- url + headers ----------------------------------------------------------------
(check "url appends /messages"
       "https://api.anthropic.com/v1/messages"
       (la/url anth))

(check "headers carry x-api-key + the pinned version + content type"
       ["-H" "x-api-key: test-key"
        "-H" "anthropic-version: 2023-06-01"
        "-H" "Content-Type: application/json"]
       (la/headers anth))

;; -- the typed SSE fold ----------------------------------------------------------
(check "fold-event appends text deltas"
       "hello"
       (:content (reduce la/fold-event empty-acc
                         [{:type "content_block_delta" :index 0
                           :delta {:type "text_delta" :text "hel"}}
                          {:type "content_block_delta" :index 0
                           :delta {:type "text_delta" :text "lo"}}])))

(check "fold-event folds thinking deltas into :reasoning"
       "hmm"
       (:reasoning (reduce la/fold-event empty-acc
                           [{:type "content_block_delta" :index 0
                             :delta {:type "thinking_delta" :thinking "hm"}}
                            {:type "content_block_delta" :index 0
                             :delta {:type "thinking_delta" :thinking "m"}}])))

(check "fold-event seeds a tool_use and appends its arguments"
       [{:name "board" :arguments "{}"}]
       (vals (:tool-calls (reduce la/fold-event empty-acc
                                  [{:type "content_block_start" :index 0
                                    :content_block {:type "tool_use" :id "tu_1"
                                                    :name "board"}}
                                   {:type "content_block_delta" :index 0
                                    :delta {:type "input_json_delta"
                                            :partial_json "{}"}}]))))

(check "fold-event survives an input_json_delta with no seeded block"
       [{:name "" :arguments "{}"}]
       (vals (:tool-calls (reduce la/fold-event empty-acc
                                  [{:type "content_block_delta" :index 0
                                    :delta {:type "input_json_delta"
                                            :partial_json "{}"}}]))))

(check "fold-event merges both usage sides and maps the finish"
       ["stop" {:prompt_tokens 7 :completion_tokens 3 :total_tokens 10}]
       (let [acc (reduce la/fold-event empty-acc
                         [{:type "message_start"
                           :message {:usage {:input_tokens 7}}}
                          {:type "message_delta"
                           :delta {:stop_reason "end_turn"}
                           :usage {:output_tokens 3}}])]
         [(:finish_reason acc) (la/usage {:usage (:usage acc)})]))

(check "stop-reason->finish maps the chat vocabulary"
       ["stop" "tool_calls" "length" "stop"]
       (mapv la/stop-reason->finish ["end_turn" "tool_use" "max_tokens" "stop_sequence"]))

(check "delta? sees text/thinking, not tool arguments or ping"
       [true true false false]
       (mapv la/delta? [{:type "content_block_delta"
                         :delta {:type "text_delta" :text "a"}}
                        {:type "content_block_delta"
                         :delta {:type "thinking_delta" :thinking "a"}}
                        {:type "content_block_delta"
                         :delta {:type "input_json_delta" :partial_json "{}"}}
                        {:type "ping"}]))

;; -- usage ------------------------------------------------------------------------
(check "usage normalizes to the billing shape"
       {:prompt_tokens 100 :completion_tokens 20 :total_tokens 120
        :cached-input-tokens 40 :cache-write-tokens 60}
       (la/usage {:usage {:input_tokens 100 :output_tokens 20
                          :cache_read_input_tokens 40
                          :cache_creation_input_tokens 60}}))

(check "usage is nil without a usage map"
       nil
       (la/usage {:content []}))

(check "llm/cache-usage reads the Anthropic cache_read_input_tokens spelling"
       {:cached-input-tokens 20 :cache-write-tokens 100}
       (llm/cache-usage {:input_tokens 50 :output_tokens 5
                         :cache_read_input_tokens 20
                         :cache_creation_input_tokens 100}))

;; -- resp->action -------------------------------------------------------------------
(check "resp->action reads tool_use blocks"
       {:tool-call {:name "board" :args {:argv ["ls"]}}}
       (la/resp->action {:content [{:type "tool_use" :id "tu_1" :name "board"
                                    :input {:argv ["ls"]}}]}
                        llm/content->action))

(check "resp->action collects several tool_use blocks"
       {:tool-calls [{:name "a" :args {}} {:name "b" :args {:x 1}}]}
       (la/resp->action {:content [{:type "tool_use" :id "1" :name "a" :input {}}
                                   {:type "tool_use" :id "2" :name "b"
                                    :input {:x 1}}]}
                        llm/content->action))

(check "resp->action parses EDN text"
       {:done "ok"}
       (la/resp->action {:content [{:type "text" :text (pr-str {:done "ok"})}]}
                        llm/content->action))

(check "resp->action falls back to the raw text when it is not an action"
       "hello there"
       (la/resp->action {:content [{:type "text" :text "hello there"}]}
                        llm/content->action))

(check "resp->action is nil on empty content"
       nil
       (la/resp->action {:content []} llm/content->action))

;; -- resp->result through both response shapes ---------------------------------------
(check "resp->result reads a raw Messages response"
       {:action {:done "ok"} :usage nil}
       (llm/resp->result anth []
                         {:content [{:type "text" :text (pr-str {:done "ok"})}]}))

(check "resp->result reads the assembled stream shape and normalizes usage"
       {:action {:tool-call {:name "board" :args {}}}
        :usage {:prompt_tokens 5 :completion_tokens 2 :total_tokens 7}}
       (llm/resp->result anth []
                         {:choices [{:index 0
                                     :message {:role "assistant" :content ""
                                               :tool_calls [{:index 0
                                                             :function {:name "board"
                                                                        :arguments "{}"}}]}}]
                          :usage {:input_tokens 5 :output_tokens 2}}))

(with-redefs [llm/curl-http (fn [_ _]
                              (json/write-str {:content [{:type "text"
                                                          :text (pr-str {:done "ok"})}]
                                               :usage {:input_tokens 7
                                                       :output_tokens 3}}))]
  (check "completion->result returns the action and usage together"
         {:action {:done "ok"}
          :usage {:prompt_tokens 7 :completion_tokens 3 :total_tokens 10}}
         (llm/completion->result anth [])))

;; -- the provider fn (the agent loop's seam) -------------------------------------------
(check "provider builds the action from tool_use blocks"
       {:tool-call {:name "board" :args {:argv ["ls"]}}}
       ((llm/provider anth (fn [_ _]
                            (json/write-str {:content [{:type "tool_use" :id "tu"
                                                        :name "board"
                                                        :input {:argv ["ls"]}}]})))
        {:context {:task "t"}}))

(check "provider throws on an empty anthropic response"
       true
       (try ((llm/provider anth (fn [_ _] (json/write-str {:content []})))
             {:context {:task "t"}})
            (catch Exception _ true)))

;; -- built-in providers ------------------------------------------------------------------
(let [opts {:settings-file "/nonexistent-faraday-settings.json"
            :auth-file "/nonexistent-faraday-auth.json"}
      config (cfg/load-config opts)]
  (check "the built-in :anthropic provider resolves"
         {:provider-type "anthropic"
          :base-url "https://api.anthropic.com/v1"
          :model "claude-sonnet-5"}
         (select-keys (cfg/resolve-provider config :anthropic opts)
                      [:provider-type :base-url :model]))
  (check "the built-in :openai provider resolves"
         {:provider-type "openai-completions"
          :base-url "https://api.openai.com/v1"
          :model "gpt-5"}
         (select-keys (cfg/resolve-provider config :openai opts)
                      [:provider-type :base-url :model])))

;; -- REAL transport: curl against a local SSE server ---------------------------------------
;; The fold checks above never touch curl; this one proves the whole wire path:
;; the x-api-key auth + anthropic-version headers, the hoisted-system body, and
;; the typed-event reassembly through stream-http. The server records the
;; request headers and body to /tmp for the assertions below.
(def port 18741)
(def hdr-file "/tmp/faraday-anthropic-headers.txt")
(def req-file "/tmp/faraday-anthropic-req.json")
(def py-file (java.io.File. (str (System/getProperty "java.io.tmpdir")
                                 "/faraday-anthropic-sse-" port ".py")))
(spit py-file
      (str/join (str (char 10))
                ["import http.server, time, json, sys"
                 "class H(http.server.BaseHTTPRequestHandler):"
                 "    def do_POST(self):"
                 "        n = int(self.headers.get('Content-Length', 0))"
                 "        body = self.rfile.read(n)"
                 (str "        open('" req-file "', 'wb').write(body)")
                 (str "        open('" hdr-file "', 'w').write(repr(dict(self.headers)))")
                 "        self.send_response(200)"
                 "        self.send_header('Content-Type', 'text/event-stream')"
                 "        self.end_headers()"
                 "        def emit(event, payload):"
                 "            self.wfile.write(('event: ' + event + chr(10) + 'data: ' + json.dumps(payload) + chr(10) + chr(10)).encode())"
                 "            self.wfile.flush()"
                 "            time.sleep(0.01)"
                 "        emit('message_start', {'type': 'message_start', 'message': {'usage': {'input_tokens': 7}}})"
                 "        emit('content_block_delta', {'type': 'content_block_delta', 'index': 0, 'delta': {'type': 'text_delta', 'text': 'hel'}})"
                 "        emit('content_block_delta', {'type': 'content_block_delta', 'index': 0, 'delta': {'type': 'text_delta', 'text': 'lo'}})"
                 "        emit('message_delta', {'type': 'message_delta', 'delta': {'stop_reason': 'end_turn'}, 'usage': {'output_tokens': 3}})"
                 "        emit('message_stop', {'type': 'message_stop'})"
                 "    def log_message(self, *a):"
                 "        pass"
                 "http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), H).serve_forever()"]))

(def srv (-> (ProcessBuilder. ["python3" (.getPath py-file) (str port)])
             (.redirectErrorStream true)
             (.start)))
(Thread/sleep 600)

(let [cfg (assoc anth :base-url (str "http://127.0.0.1:" port) :stream true)
      deltas (atom [])
      res (llm/completion->result cfg msgs (fn [t] (swap! deltas conj t)))]
  (.destroy srv)
  (check "the real anthropic stream reassembles the content"
         "hello" (:action res))
  (check "the real anthropic stream reports normalized usage"
         {:prompt_tokens 7 :completion_tokens 3 :total_tokens 10}
         (:usage res))
  (check "the real stream called on-delta per text delta"
         2 (count @deltas))
  (let [headers (slurp hdr-file)]
    (check "the wire carried x-api-key auth"
           true (str/includes? headers "test-key"))
    (check "the wire carried the pinned anthropic version"
           true (str/includes? headers "2023-06-01")))
  (let [body (json/read-str (slurp req-file) :key-fn keyword)]
    (check "the wire body hoisted the system prompt"
           "you are terse" (:system body))
    (check "the wire body required max_tokens"
           8192 (:max_tokens body))
    (check "the wire body streamed"
           true (:stream body))))

(println "ALL PASS llm_anthropic_test")
