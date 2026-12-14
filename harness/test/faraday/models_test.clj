;; faraday.models-test — the local-endpoint + model-catalog feature end to end:
;; /models body parsing (OpenAI + llama.cpp shapes), pick-model tiers, loopback
;; locality, the models.dev catalog rows/search, the built-in :local/:qwen
;; resolution, and the REAL curl transport against a local fake server — both
;; the GET /models discovery and a keyless POST /chat/completions whose wire
;; headers are recorded (proving no Authorization rides a keyless local call).
;; Hermetic except the localhost server. Run:
;;   cd harness && jolt run test/faraday/models_test.clj
(ns faraday.models-test
  (:require [clojure.string :as str]
            [faraday.harness.config :as cfg]
            [faraday.harness.llm :as llm]
            [faraday.harness.models :as lm]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- /models body parsing ------------------------------------------------------
(check "models-from-body reads the OpenAI data shape"
       ["qwen3-30b-a3b" "qwen4-35b-a3b"]
       (lm/models-from-body "{\"data\": [{\"id\": \"qwen4-35b-a3b\"}, {\"id\": \"qwen3-30b-a3b\"}]}"))
(check "models-from-body reads the llama.cpp models shape"
       ["glm-4.7" "qwen4-35b-a3b"]
       (lm/models-from-body "{\"models\": [{\"name\": \"qwen4-35b-a3b\"}, {\"name\": \"glm-4.7\"}]}"))
(check "models-from-body reads a bare id list"
       ["a" "b"]
       (lm/models-from-body "[\"b\", \"a\"]"))
(check "models-from-body reads EDN keyword keys"
       ["x"]
       (lm/models-from-body {:data [{:id "x"}]}))
(check "models-from-body garbage is empty, never a throw"
       []
       (lm/models-from-body "{\"error\": \"boom\"}"))
(check "models-from-body nil is empty"
       []
       (lm/models-from-body nil))

;; -- pick-model ----------------------------------------------------------------
(check "pick-model exact wins"
       "qwen4-35b-a3b"
       (lm/pick-model ["qwen4-35b-a3b" "qwen4-35b-a3b-gptq"] "qwen4-35b-a3b"))
(check "pick-model case-insensitive exact"
       "qwen4-35b-a3b"
       (lm/pick-model ["qwen4-35b-a3b"] "QWEN4-35B-A3B"))
(check "pick-model prefix"
       "qwen4-35b-a3b"
       (lm/pick-model ["qwen4-35b-a3b" "qwen4-35b-a3b-gptq"] "qwen4"))
(check "pick-model substring"
       "qwen4-35b-a3b"
       (lm/pick-model ["qwen4-35b-a3b" "glm-4.7"] "a3b"))
(check "pick-model miss is nil"
       nil
       (lm/pick-model ["glm-4.7"] "mistral"))

;; -- endpoint locality -----------------------------------------------------------
(check "local-endpoint? localhost" true (lm/local-endpoint? {:base-url "http://localhost:8000/v1"}))
(check "local-endpoint? 127.0.0.1" true (lm/local-endpoint? {:base-url "http://127.0.0.1:18742/v1"}))
(check "local-endpoint? :local provider alias" true (lm/local-endpoint? {:provider :local :base-url "http://any"}))
(check "local-endpoint? remote is false" false (lm/local-endpoint? {:provider :deepseek :base-url "https://api.deepseek.com/v1"}))

;; -- models.dev catalog -----------------------------------------------------------
(check "catalog-rows reads cost/context/tool-call"
       [{:id "qwen-plus" :name "Qwen Plus" :context 1000000 :input-cost 0.4 :output-cost 1.2 :tool-call true}]
       (lm/catalog-rows {"models" {"qwen-plus" {"name" "Qwen Plus"
                                                "limit" {"context" 1000000}
                                                "cost" {"input" 0.4 "output" 1.2}
                                                "tool_call" true}}}))
(check "catalog-search finds qwen across providers"
       1
       (count (lm/catalog-search {"alibaba" {"models" {"qwen-plus" {"name" "Qwen Plus"}}}
                                  "openai" {"models" {"gpt-5" {"name" "GPT-5"}}}}
                                 "qwen")))

;; -- built-in provider resolution --------------------------------------------------
(check ":local built-in resolves keyless with no model"
       nil
       (:model (cfg/resolve-provider cfg/builtin-defaults "local" {})))
(check ":local built-in base-url"
       "http://localhost:8000/v1"
       (:base-url (cfg/resolve-provider cfg/builtin-defaults "local" {})))
(check ":local entry declares no key"
       true
       (let [e (get-in cfg/builtin-defaults [:providers :local])]
         (and (nil? (:api-key-env e)) (nil? (:api-key e)))))
(check ":qwen built-in speaks dashscope compatible-mode"
       "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"
       (:base-url (cfg/resolve-provider cfg/builtin-defaults "qwen" {})))
(check ":qwen built-in model"
       "qwen-plus"
       (:model (cfg/resolve-provider cfg/builtin-defaults "qwen" {})))
(check ":qwen entry reads its key from DASHSCOPE_API_KEY"
       "DASHSCOPE_API_KEY"
       (:api-key-env (get-in cfg/builtin-defaults [:providers :qwen])))

;; -- REAL transport: curl against a local fake server ------------------------------
;; Proves the whole local path: GET /models discovery through llm/local-models and
;; ensure-model, plus a keyless POST /chat/completions whose recorded wire headers
;; must carry NO Authorization (a local vllm/llama.cpp runs keyless).
(def port 18742)
(def hdr-file "/tmp/faraday-models-headers.txt")
(def py-file (java.io.File. (str (System/getProperty "java.io.tmpdir")
                                 "/faraday-models-" port ".py")))
(spit py-file
      (str/join (str (char 10))
                ["import http.server, json, sys"
                 "class H(http.server.BaseHTTPRequestHandler):"
                 "    def do_GET(self):"
                 "        self.send_response(200)"
                 "        self.send_header('Content-Type', 'application/json')"
                 "        self.end_headers()"
                 "        self.wfile.write(json.dumps({\"data\": [{\"id\": \"qwen4-35b-a3b\"}, {\"id\": \"qwen3-30b-a3b\"}]}).encode())"
                 "    def do_POST(self):"
                 "        n = int(self.headers.get('Content-Length', 0))"
                 "        self.rfile.read(n)"
                 (str "        open('" hdr-file "', 'w').write(repr(dict(self.headers)))")
                 "        self.send_response(200)"
                 "        self.send_header('Content-Type', 'application/json')"
                 "        self.end_headers()"
                 "        resp = {\"choices\": [{\"message\": {\"role\": \"assistant\", \"content\": \"hi\"}, \"finish_reason\": \"stop\"}], \"usage\": {\"prompt_tokens\": 5, \"completion_tokens\": 1, \"total_tokens\": 6}}"
                 "        self.wfile.write(json.dumps(resp).encode())"
                 "    def log_message(self, *a):"
                 "        pass"
                 "http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), H).serve_forever()"]))

(def srv (-> (ProcessBuilder. ["python3" (.getPath py-file) (str port)])
             (.redirectErrorStream true)
             (.start)))
(Thread/sleep 600)

(let [base (str "http://127.0.0.1:" port "/v1")
      local-cfg {:provider :local :base-url base}]
  (check "the real /models endpoint lists served models"
         ["qwen3-30b-a3b" "qwen4-35b-a3b"]
         (llm/local-models local-cfg))
  (check "ensure-model discovers the first served model for :local"
         "qwen3-30b-a3b"
         (:model (llm/ensure-model local-cfg)))
  (check "ensure-model leaves a named model alone"
         "qwen4-35b-a3b"
         (:model (llm/ensure-model (assoc local-cfg :model "qwen4-35b-a3b"))))
  (let [res (llm/completion->result (assoc local-cfg :model "qwen4-35b-a3b")
                                    [{:role "user" :content "hi"}])]
    (check "the keyless local chat completion returns the message"
           "hi"
           (:action res))
    (let [hdrs (slurp hdr-file)]
      (check "the keyless wire carried no Authorization header"
             false
             (str/includes? hdrs "Authorization")))))

(let [dead {:provider :local :base-url "http://127.0.0.1:1/v1"}
      thrown (try (llm/ensure-model dead) false (catch Exception e true))]
  (check "ensure-model throws when the local server is down" true thrown))

;; -- the listing verdicts (ported from nodecode's check-model-offered /
;; check-model-id: a pick is where an id is committed) --------------------------------
(check "check-offered passes an offered id"
       nil
       (lm/check-offered ["halo/qwen4"] "halo/qwen4"))
(check "check-offered refuses an unlisted id, naming what is offered"
       true
       (boolean (re-find #"halo/qwen4" (str (lm/check-offered ["halo/qwen4"] "halo/qwen3")))))
(check "check-offered is no verdict on an empty listing"
       nil
       (lm/check-offered [] "anything"))
(check "check-offered honours a declared unlisted id"
       nil
       (lm/check-offered ["halo/qwen4"] "private/id" ["private/id"]))
(check "check-offered counts the overflow past twelve"
       true
       (boolean (re-find #"and 3 more" (lm/check-offered (map (fn [i] (str "m" i)) (range 15)) "zz"))))
(check "listable? needs a base-url"
       [true false]
       [(lm/listable? {:base-url "http://x/v1"}) (lm/listable? {})])
(check "a display name is never translated into an id"
       true
       (boolean (re-find #"qwen-plus"
                         (str (lm/check-model-id "Qwen Plus" nil
                                                 {"alibaba" {"models" {"qwen-plus" {"name" "Qwen Plus"}}}})))))
(check "an unlisted private id stays legal"
       nil
       (lm/check-model-id "my/private-id" nil {}))
(check "an empty id is refused"
       true
       (boolean (lm/check-model-id "" nil {})))
(check "provider-key-for-url finds the block that names the url"
       "halo-key"
       (cfg/provider-key-for-url {:providers {:halo {:base-url "https://stryx.tail1cf115.ts.net/v1"
                                                     :api-key "halo-key"}}}
                                 {}
                                 "https://stryx.tail1cf115.ts.net/v1"))
(check "provider-key-for-url is nil for an unnamed url"
       nil
       (cfg/provider-key-for-url {:providers {}} {} "http://localhost:8000/v1"))

(.destroy srv)
(println "ALL PASS models_test")
