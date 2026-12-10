;; faraday.bdd.batching-steps — Gherkin steps for the batching feature
;; (spec/batching.feature). Drives the pure pieces: the agentic system prompt
;; (faraday.harness.prompt/agentic-system) guides batching, and resp->result turns
;; a multi-tool_call chat response into a :tool-calls batch (or a single
;; :tool-call). The concurrent run-batch execution is pinned in
;; test/faraday/batching_test.clj. Joins steps.clj raw-defs via reduce-into.
(ns faraday.bdd.batching-steps
  (:require [clojure.string :as str]
            [faraday.harness.prompt :as prompt]
            [faraday.harness.llm :as llm]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- two-call-resp []
  {:choices [{:message {:tool_calls
                        [{:function {:name "read_file" :arguments "{\"path\": \"a.txt\"}"}}
                         {:function {:name "read_file" :arguments "{\"path\": \"b.txt\"}"}}]}}]})

(defn- one-call-resp []
  {:choices [{:message {:tool_calls
                        [{:function {:name "read_file" :arguments "{\"path\": \"a.txt\"}"}}]}}]})

(def defs
  [;; -- the system prompt ------------------------------------------------------
   [#"^Given the agentic system prompt$"
    (fn [] (swap! ctx assoc :sys prompt/agentic-system) true)]
   [#"^Then it invites a batch of independent tool calls$"
    (fn [] (assert! (str/includes? (:sys @ctx) "a batch of independent tool calls")
                    "the prompt does not invite batching") true)]
   [#"^And it has a Batching rule that says run concurrently$"
    (fn [] (assert! (and (str/includes? (:sys @ctx) "Batching:")
                         (str/includes? (:sys @ctx) "concurrently"))
                    "the prompt lacks the concurrent Batching rule") true)]
   ;; -- resp->result parsing ---------------------------------------------------
   [#"^Given a chat response with two read_file tool_calls$"
    (fn [] (swap! ctx assoc :resp (two-call-resp)) true)]
   [#"^Given a chat response with one read_file tool_call$"
    (fn [] (swap! ctx assoc :resp (one-call-resp)) true)]
   [#"^When I turn the response into an action$"
    (fn [] (let [r (llm/resp->result {:provider "openai-completions" :model "m"} [] (:resp @ctx))]
             (swap! ctx assoc :action (:action r))
             true))]
   [#"^Then the response yields a batch of ([0-9]+) tool calls$"
    (fn [n] (assert! (= (Integer/parseInt n) (count (:tool-calls (:action @ctx))))
                     (str "batch size: " (pr-str (:action @ctx)))) true)]
   [#"^Then the response yields a single tool call$"
    (fn [] (assert! (map? (:tool-call (:action @ctx)))
                    (str "not a single tool-call: " (pr-str (:action @ctx)))) true)]])
