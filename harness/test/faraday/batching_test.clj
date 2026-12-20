;; faraday.batching-test — Phase 3: the model batches independent tool calls.
;; qwen4-35b-a3b was confirmed live to emit 2-4 tool_calls in one response, and
;; faraday already parses them (openai-resp->au -> {:tool-calls ..}) and runs
;; them concurrently (run-batch); the only blocker was the system prompt saying
;; "each reply is one tool call". These checks pin the prompt guidance, the
;; multi-call parsing, and the loop actually executing a batch. Run:
;;   cd harness && jolt run test/faraday/batching_test.clj
(ns faraday.batching-test
  (:require [clojure.string :as str]
            [faraday.harness.prompt :as prompt]
            [faraday.harness.llm :as llm]
            [faraday.harness.turn :as turn]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- the system prompt guides batching ---------------------------------------
(check "the prompt invites a batch of independent tool calls" true
       (str/includes? prompt/agentic-system "a batch of independent tool calls"))
(check "the prompt has a dedicated Batching rule" true
       (str/includes? prompt/agentic-system "Batching:"))
(check "the batching rule says run concurrently" true
       (str/includes? prompt/agentic-system "concurrently"))
(check "the batching rule warns against one per turn" true
       (str/includes? prompt/agentic-system "never one per turn"))

;; -- multi-call responses parse to a batch -----------------------------------
(let [resp {:choices [{:message {:tool_calls
                                 [{:function {:name "read_file" :arguments "{\"path\": \"a.txt\"}"}}
                                  {:function {:name "read_file" :arguments "{\"path\": \"b.txt\"}"}}]}}]}
      action (:action (llm/resp->result {:provider "openai-completions" :model "m"} [] resp))]
  (check "two tool_calls parse to a :tool-calls batch" 2 (count (:tool-calls action)))
  (check "the batch keeps each call's name" #{"read_file"} (set (map :name (:tool-calls action)))))

(let [resp {:choices [{:message {:tool_calls
                                 [{:function {:name "read_file" :arguments "{\"path\": \"a.txt\"}"}}]}}]}
      action (:action (llm/resp->result {:provider "openai-completions" :model "m"} [] resp))]
  (check "a single tool_call still parses to :tool-call" true (map? (:tool-call action))))

;; -- the loop runs a batch concurrently --------------------------------------
(let [execed (atom [])
      calls (atom 0)
      call (fn [_]
             (if (= 1 (swap! calls inc))
               {:tool-calls [{:name "read_file" :args {:path "a.txt"}}
                             {:name "read_file" :args {:path "b.txt"}}]}
               {:done "ok"}))
      exec (fn [_name args] (swap! execed conj (:path args)) {:status :ok :stdout "x" :stderr ""})
      state (atom {})]
  (turn/run-turn! {:call call :exec exec :system "s" :max-turns 20} state [{:role :user :content "read both"}])
  (check "the batch executed both calls" #{"a.txt" "b.txt"} (set @execed)))

;; -- a batch submitted after the pool shuts down stops cleanly ----------------
;; (the quit race: a RejectedExecutionException from the closed agent gate used
;; to fault the turn and dump a crash image; now the batch comes back as an
;; interrupted tool result the turn can stop on)
(let [rejected (turn/run-batch (fn [it] [{:role :tool-result :name it}])
                               ["a" "b"]
                               (fn [_ _] (throw (java.util.concurrent.RejectedExecutionException. "pool closed"))))]
  (check "a rejected batch comes back as one result per item" 2 (count rejected))
  (check "every rejected item is an interrupted tool result naming the exit" true
         (every? #(and (:interrupted? %) (str/includes? (:error %) "process exiting")) rejected)))
(check "an ordinary batch still returns entries in item order"
       ["t-a" "t-b"]
       (map :name (turn/run-batch (fn [it] [{:name (str "t-" it)}]) ["a" "b"])))

;; -- the batch actually runs concurrently, not serially ----------------------
;; structural proof, not wall-clock timing: every item waits on a barrier that
;; only opens once ALL items have arrived. A serial submit->deref->submit loop
;; would leave item 1 alone at the barrier (timeout); run-batch submits every
;; future up front (mapv submit) before derefing any, so all arrive and the
;; barrier opens. If this passes, the batch genuinely overlapped.
(let [n 3
      barrier (java.util.concurrent.CyclicBarrier. n)
      arrived (atom 0)
      f (fn [it]
          (swap! arrived inc)
          (.await barrier 10 java.util.concurrent.TimeUnit/SECONDS)
          [{:role :tool-result :name it}])
      results (turn/run-batch f (map str (range n)))]
  (check "a batch fans out: all items reached the barrier (true concurrency)" n (count results))
  (check "every item arrived at the barrier" n @arrived))

(println "ALL PASS batching_test")
