;; faraday.harness.llm unit suite (TDD layer, clojure.test).
;; Pure contracts of the one chat/completions provider: request body shape,
;; the streaming reassembly fold, response->action, content->action parsing,
;; usage accounting, and message building. No network, no subprocess: the
;; streaming transport itself is covered by llm_stream_real_test.clj (SSE
;; fixture) and llm_stream_scenari_test.clj (BDD).
;;
;; Run: cd harness && jolt run test/faraday/llm_unit_test.clj
(ns faraday.llm-unit-test
  (:require [clojure.test :refer [deftest is testing run-tests]]
            [clojure.string :as str]
            [clojure.data.json :as json]
            [faraday.harness.llm :as llm]))

(def empty-acc {:content "" :reasoning "" :tool-calls {} :usage nil :finish_reason nil})

;; -- request-body ------------------------------------------------------------

(deftest request-body-shape
  (testing "defaults to temperature 0 and the given model"
    (let [b (llm/request-body {:model "m"} [{:role "user" :content "hi"}])]
      (is (= "m" (:model b)))
      (is (= 0 (:temperature b)))
      (is (= [{:role "user" :content "hi"}] (:messages b)))
      (is (not (contains? b :stream)))
      (is (not (contains? b :tools)))))
  (testing "stream flag and tools + tool-choice"
    (let [b (llm/request-body
             {:model "m" :stream true
              :tools [{:type "function" :function {:name "board" :parameters {}}}]
              :tool-choice "auto"}
             [])]
      (is (true? (:stream b)))
      (is (= "auto" (:tool-choice b)))
      (is (= [{:type "function" :function {:name "board" :parameters {}}}] (:tools b)))))
  (testing "reasoning maps to the DeepSeek effort field (low/high/max only)"
    (is (= "low" (:effort (llm/request-body {:model "m" :reasoning "low"} []))))
    (is (= "high" (:effort (llm/request-body {:model "m" :reasoning "high"} []))))
    (is (= "max" (:effort (llm/request-body {:model "m" :reasoning "max"} []))))
    (is (not (contains? (llm/request-body {:model "m" :reasoning "none"} []) :effort))))
  (testing "max-tokens and logprobs pass through"
    (let [b (llm/request-body {:model "m" :max-tokens 512 :logprobs true :top-logprobs 20} [])]
      (is (= 512 (:max_tokens b)))
      (is (true? (:logprobs b)))
      (is (= 20 (:top_logprobs b))))))

(deftest effort-level
  (is (= "low" (llm/effort-level "low")))
  (is (= "high" (llm/effort-level :high)))
  (is (nil? (llm/effort-level "medium")))
  (is (nil? (llm/effort-level nil))))

;; -- fold-stream-chunk (the reassembly fold) ---------------------------------

(deftest fold-stream-chunk-concatenates
  (let [acc (reduce llm/fold-stream-chunk empty-acc
                    [{:choices [{:index 0 :delta {:content "hel" :reasoning_content "think"}}]}
                     {:choices [{:index 0 :delta {:content "lo" :reasoning_content "ing"}}]}])]
    (is (= "hello" (:content acc)))
    (is (= "thinking" (:reasoning acc)))))

(deftest fold-stream-chunk-tool-calls-merge-by-index
  (let [acc (reduce llm/fold-stream-chunk empty-acc
                    [{:choices [{:index 0 :delta {:tool_calls [{:index 0 :function {:name "read_file" :arguments "p=a"}}]}}]}
                     {:choices [{:index 0 :delta {:tool_calls [{:index 0 :function {:arguments ";s=1"}}]}}]}])]
    (is (= {0 {:name "read_file" :arguments "p=a;s=1"}} (:tool-calls acc)))))

(deftest fold-stream-chunk-last-wins
  (let [acc (reduce llm/fold-stream-chunk empty-acc
                    [{:choices [{:index 0 :finish_reason "length"}] :usage {:total_tokens 1}}
                     {:choices [{:index 0 :finish_reason "stop"}] :usage {:total_tokens 2}}])]
    (is (= "stop" (:finish_reason acc)))
    (is (= {:total_tokens 2} (:usage acc)))))

(deftest fold-stream-chunk-empty-delta-no-op
  (is (= empty-acc (llm/fold-stream-chunk empty-acc {:choices []}))))

;; -- stream-acc->response ----------------------------------------------------

(deftest stream-acc->response-roundtrip
  (let [acc {:content "hello" :reasoning "think"
             :tool-calls {0 {:name "board" :arguments "{}"}}
             :usage {:total_tokens 5} :finish_reason "stop"}
        resp (llm/stream-acc->response acc)]
    (is (= "hello" (get-in resp [:choices 0 :message :content])))
    (is (= "think" (get-in resp [:choices 0 :message :reasoning_content])))
    (is (= "stop" (get-in resp [:choices 0 :finish_reason])))
    (is (= {:total_tokens 5} (:usage resp)))
    (is (= [{:index 0 :function {:name "board" :arguments "{}"}}]
           (get-in resp [:choices 0 :message :tool_calls])))))

;; -- resp->result ------------------------------------------------------------

(defn- resp [content & {:keys [tool-calls usage finish_reason]}]
  {:choices [{:index 0
              :message {:role "assistant" :content content
                        :tool_calls tool-calls}
              :finish_reason finish_reason}]
   :usage usage})

(deftest resp->result-actions
  (testing "single tool call becomes :tool-call"
    (is (= {:tool-call {:name "board" :args {}}}
           (:action (llm/resp->result {} []
                     (resp nil :tool-calls [{:index 0 :function {:name "board" :arguments "{}"}}]))))))
  (testing "several tool calls become :tool-calls"
    (let [a (:action (llm/resp->result {} []
                       (resp nil :tool-calls [{:index 0 :function {:name "a" :arguments "{}"}}
                                              {:index 1 :function {:name "b" :arguments "{}"}}])))]
      (is (= ["a" "b"] (mapv :name (:tool-calls a))))))
  (testing "plain text becomes the string itself"
    (is (= "hi there" (:action (llm/resp->result {} [] (resp "hi there"))))))
  (testing "EDN content parses into an action map"
    (is (= {:done "ok"} (:action (llm/resp->result {} [] (resp "{:done \"ok\"}"))))))
  (testing "empty content is a nil action"
    (is (nil? (:action (llm/resp->result {} [] (resp "")))))
    (is (nil? (:action (llm/resp->result {} [] (resp nil))))))
  (testing "usage is extracted"
    (is (= {:prompt_tokens 9 :completion_tokens 3 :total_tokens 12}
           (:usage (llm/resp->result {} []
                     (resp "hi" :usage {:prompt_tokens 9 :completion_tokens 3 :total_tokens 12})))))))

;; -- content->action ---------------------------------------------------------

(deftest content->action-parsing
  (testing "bare EDN map"
    (is (= {:tool-call {:name "board" :args {}}}
           (llm/content->action "{:tool-call {:name \"board\" :args {}}}"))))
  (testing "fenced EDN"
    (is (= {:done "x"} (llm/content->action "```clojure\n{:done \"x\"}\n```"))))
  (testing "lenient bare-name map {board {:args {}}}"
    (is (= {:tool-call {:name "board" :args {:args {}}}}
           (llm/content->action "{board {:args {}}}"))))
  (testing "DSML invoke markup"
    (is (= {:tool-call {:name "run_shell" :args {:argv ["ls"]}}}
           (llm/content->action "<｜DSML｜invoke name=\"run_shell\"><parameter name=\"argv\">[\"ls\"]</parameter></｜DSML｜invoke>"))))
  (testing "JSON tool-call with string keys (reasoning-model shape)"
    (is (= {:tool-call {:name "run_shell" :args {:argv ["bash" "-c" "ls"]}}}
           (llm/content->action (json/write-str {:tool-call {:name "run_shell"
                                                             :args {:argv ["bash" "-c" "ls"]}}})))))
  (testing "JSON done"
    (is (= {:done "the answer"}
           (llm/content->action (json/write-str {:done "the answer"})))))
  (testing "JSON tool_calls batch"
    (is (= {:tool-calls [{:name "read_file" :args {:path "x.clj"}}]}
           (llm/content->action (json/write-str {:tool_calls [{:name "read_file"
                                                              :args {:path "x.clj"}}]})))))
  (testing "blank content throws"
    (is (thrown? clojure.lang.ExceptionInfo (llm/content->action "")))
    (is (thrown? clojure.lang.ExceptionInfo (llm/content->action "   ")))))

;; -- usage accounting --------------------------------------------------------

(deftest cache-usage-and-response-usage
  (is (= {:cached-input-tokens 384 :reasoning-tokens 27}
         (llm/cache-usage {:prompt_cache_hit_tokens 384
                           :completion_tokens_details {:reasoning_tokens 27}})))
  (is (= {:prompt_tokens 387 :completion_tokens 54 :total_tokens 441
          :cached-input-tokens 384 :reasoning-tokens 27}
         (llm/response-usage
          {:choices []
           :usage {:prompt_tokens 387 :completion_tokens 54 :total_tokens 441
                   :prompt_cache_hit_tokens 384
                   :completion_tokens_details {:reasoning_tokens 27}}}))))

(deftest add-usage-accumulates
  (is (= {:prompt_tokens 20 :completion_tokens 6 :total_tokens 26 :requests 2}
         (llm/add-usage
          (llm/add-usage {} {:prompt_tokens 9 :completion_tokens 3 :total_tokens 12})
          {:prompt_tokens 11 :completion_tokens 3 :total_tokens 14})))
  (testing "a nil usage still counts a request"
    (is (= {:requests 1} (llm/add-usage {} nil)))))

;; -- request->messages -------------------------------------------------------

(deftest request->messages-builds
  (testing "system + one user turn"
    (let [msgs (llm/request->messages {:context "ctx" :guidance "g"}
                                      {:model "m" :system "SYS"})]
      (is (= 2 (count msgs)))
      (is (= {:role "system" :content "SYS"} (first msgs)))
      (is (= "user" (:role (second msgs))))
      (is (str/includes? (:content (second msgs)) "ctx"))))
  (testing ":messages passes through untouched"
    (is (= [{:role "user" :content "x"}]
           (llm/request->messages {:messages [{:role "user" :content "x"}]} {})))))

;; -- stream fault: HTTP status + hint on a curl failure -----------------------
;; Regression: a provider 402 (out of credit) surfaced as a bare
;; "llm chat/completions stream failed {:exit 22 ...}" with no status; the
;; operator could not tell a billing fault from a network fault.

(deftest curl-http-status-parses-curl-error-lines
  (testing "curl -f error line yields the HTTP status"
    (is (= 402 (llm/curl-http-status "curl: (22) The requested URL returned error: 402")))
    (is (= 401 (llm/curl-http-status "curl: (22) The requested URL returned error: 401")))
    (is (= 429 (llm/curl-http-status "curl: (16) error code: 429"))))
  (testing "no status in the output yields nil"
    (is (nil? (llm/curl-http-status "")))
    (is (nil? (llm/curl-http-status "curl: (28) operation timed out")))))

(deftest stream-fault-carries-status-and-hint
  (testing "402 is surfaced as status + billing hint"
    (let [e (llm/llm-stream-fault "llm chat/completions stream failed" 22
                              "curl: (22) The requested URL returned error: 402")]
      (is (= 22 (:exit (ex-data e))))
      (is (= 402 (:status (ex-data e))))
      (is (str/includes? (ex-message e) "HTTP 402"))
      (is (str/includes? (ex-message e) "credit"))))
  (testing "a fault with no parseable status keeps the plain message and data"
    (let [e (llm/llm-stream-fault "llm chat/completions failed" 28 "curl: (28) operation timed out")]
      (is (= "llm chat/completions failed" (ex-message e)))
      (is (= 28 (:exit (ex-data e))))
      (is (not (contains? (ex-data e) :status))))))

;; -- runner ------------------------------------------------------------------

(defn -main [& _]
  (let [r (run-tests 'faraday.llm-unit-test)]
    (System/exit (if (and (zero? (:fail r)) (zero? (:error r))) 0 1))))

(-main)
