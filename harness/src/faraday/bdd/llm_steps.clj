;; faraday.bdd.llm-steps — Gherkin steps for the provider-dialect feature
;; (spec/llm_providers.feature): Anthropic Messages + OpenAI completions.
;; Kept out of faraday.bdd.steps so the dialect steps ride their own state atom
;; and never touch the sandbox/TUI fakes that ns installs. Every step drives a
;; pure function or a hermetic seam (curl-http stubbed inside the step) — no
;; network, no VM. The raw defs join faraday.bdd.steps' raw-defs before its
;; any-kw widening, so Given/When/Then/And all match on the phrase alone.
(ns faraday.bdd.llm-steps
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [faraday.harness.config :as cfg]
            [faraday.harness.llm :as llm]
            [faraday.harness.llm-anthropic :as la]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- the anthropic request body ------------------------------------------
   [#"^Given an anthropic provider cfg with model \"([^\"]+)\" and key \"([^\"]+)\"$"
    (fn [model key]
      (swap! ctx assoc :llm-cfg {:provider-type "anthropic"
                                 :base-url "https://api.anthropic.com/v1"
                                 :model model :api-key key} ) true)]
   [#"^And the messages (.+)$"
    (fn [s] (swap! ctx assoc :llm-messages (edn/read-string s)) true)]
   [#"^When I build the request body$"
    (fn [] (swap! ctx assoc :llm-body
                  (llm/request-body-for (:llm-cfg @ctx) (:llm-messages @ctx))) true)]
   [#"^Then the request body carries system \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:system (:llm-body @ctx)))
                     (str "body system: " (pr-str (:system (:llm-body @ctx))))))]
   [#"^And the request body has max_tokens ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:max_tokens (:llm-body @ctx)))
                     (str "max_tokens: " (pr-str (:max_tokens (:llm-body @ctx))))))]
   [#"^And the request body messages hold no system role$"
    (fn [] (assert! (every? #(not= "system" (:role %)) (:messages (:llm-body @ctx)))
                    "a system role survived into the body messages"))]
   [#"^And the request body has model \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:model (:llm-body @ctx)))
                     (str "model: " (pr-str (:model (:llm-body @ctx))))))]

  ;; -- tool + tool-choice conversion -----------------------------------------
   [#"^Given the OpenAI tool (.+)$"
    (fn [s] (swap! ctx assoc :llm-tool (edn/read-string s)) true)]
   [#"^When I convert the tools for anthropic$"
    (fn [] (swap! ctx assoc :llm-tools (la/tools->anthropic [(:llm-tool @ctx)])) true)]
   [#"^Then the converted tool is (.+)$"
    (fn [s] (assert! (= (edn/read-string s) (first (:llm-tools @ctx)))
                     (str "converted: " (pr-str (first (:llm-tools @ctx))))))]

  ;; -- auth headers ------------------------------------------------------------
   [#"^When I build the anthropic headers$"
    (fn [] (swap! ctx assoc :llm-headers (la/headers (:llm-cfg @ctx))) true)]
   [#"^Then the headers carry \"([^\"]+)\"$"
    (fn [s] (assert! (some #{s} (:llm-headers @ctx))
                     (str "header missing: " s " in " (pr-str (:llm-headers @ctx)))))]

  ;; -- the typed SSE event fold ---------------------------------------------------
   [#"^Given the anthropic event stream (.+)$"
    (fn [s] (swap! ctx assoc :llm-events (edn/read-string s)) true)]
   [#"^When I fold the anthropic stream$"
    (fn [] (swap! ctx assoc :llm-acc
                  (reduce la/fold-event
                          {:content "" :reasoning "" :tool-calls {}
                           :usage nil :finish_reason nil}
                          (:llm-events @ctx))) true)]
   [#"^Then the folded content is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:content (:llm-acc @ctx)))
                     (str "content: " (pr-str (:content (:llm-acc @ctx))))))]
   [#"^And the folded finish reason is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:finish_reason (:llm-acc @ctx)))
                     (str "finish: " (pr-str (:finish_reason (:llm-acc @ctx))))))]
   [#"^And the folded usage has prompt tokens ([0-9]+)$"
    (fn [n] (let [u (la/usage {:usage (:usage (:llm-acc @ctx))})]
              (assert! (= (Integer/parseInt n) (:prompt_tokens u))
                       (str "usage: " (pr-str u))))) ]
   [#"^And the folded usage has completion tokens ([0-9]+)$"
    (fn [n] (let [u (la/usage {:usage (:usage (:llm-acc @ctx))})]
              (assert! (= (Integer/parseInt n) (:completion_tokens u))
                       (str "usage: " (pr-str u))))) ]
   [#"^Then the folded tool call is named \"([^\"]+)\"$"
    (fn [s] (assert! (some #(= s (:name %)) (vals (:tool-calls (:llm-acc @ctx))))
                     (str "tool calls: " (pr-str (:tool-calls (:llm-acc @ctx))))))]
   [#"^And the folded tool call has arguments \"([^\"]*)\"$"
    (fn [s] (assert! (some #(= s (:arguments %)) (vals (:tool-calls (:llm-acc @ctx))))
                     (str "tool calls: " (pr-str (:tool-calls (:llm-acc @ctx))))))]

  ;; -- response -> action through the shared contract ------------------------------
   [#"^And an anthropic response whose text content is (.+)$"
    (fn [s] (swap! ctx assoc :llm-resp
                   {:content [{:type "text" :text (pr-str (edn/read-string s))}]
                    :stop_reason "end_turn"}) true)]
   [#"^And an anthropic response with a tool_use block named \"([^\"]+)\" and input (.+)$"
    (fn [name input]
      (swap! ctx assoc :llm-resp
             {:content [{:type "tool_use" :id "tu_1" :name name
                         :input (edn/read-string input)}]
              :stop_reason "tool_use"}) true)]
   [#"^When the completion result is built$"
    (fn [] (let [body (json/write-str (:llm-resp @ctx))]
             (with-redefs [llm/curl-http (fn [_ _] body)]
               (swap! ctx assoc :llm-result
                      (llm/completion->result (:llm-cfg @ctx)
                                              (or (:llm-messages @ctx) []))))
             true))]
   [#"^Then the parsed action is (.+)$"
    (fn [s] (assert! (= (edn/read-string s) (:action (:llm-result @ctx)))
                     (str "action: " (pr-str (:action (:llm-result @ctx))))))]
   [#"^Then the action calls a tool named \"([^\"]+)\"$"
    (fn [s] (assert! (= s (get-in (:action (:llm-result @ctx)) [:tool-call :name]))
                     (str "action: " (pr-str (:action (:llm-result @ctx))))))]
   [#"^And the action args are (.+)$"
    (fn [s] (assert! (= (edn/read-string s)
                        (get-in (:action (:llm-result @ctx)) [:tool-call :args]))
                     (str "args: " (pr-str (get-in (:action (:llm-result @ctx))
                                                 [:tool-call :args])))))]

  ;; -- usage normalization ------------------------------------------------------
   [#"^Given the anthropic usage (.+)$"
    (fn [s] (swap! ctx assoc :llm-usage (edn/read-string s)) true)]
   [#"^When I normalize the anthropic usage$"
    (fn [] (swap! ctx assoc :llm-nusage (la/usage {:usage (:llm-usage @ctx)})) true)]
   [#"^Then the usage has prompt tokens ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:prompt_tokens (:llm-nusage @ctx)))
                     (str "usage: " (pr-str (:llm-nusage @ctx)))))]
   [#"^And the usage has completion tokens ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:completion_tokens (:llm-nusage @ctx)))
                     (str "usage: " (pr-str (:llm-nusage @ctx)))))]
   [#"^And the usage has total tokens ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:total_tokens (:llm-nusage @ctx)))
                     (str "usage: " (pr-str (:llm-nusage @ctx)))))]
   [#"^And the usage has cached input tokens ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:cached-input-tokens (:llm-nusage @ctx)))
                     (str "usage: " (pr-str (:llm-nusage @ctx)))))]
   [#"^And the usage has cache write tokens ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:cache-write-tokens (:llm-nusage @ctx)))
                     (str "usage: " (pr-str (:llm-nusage @ctx)))))]

  ;; -- built-in provider resolution -------------------------------------------------
   [#"^Given a clean settings surface$"
    (fn [] (swap! ctx assoc :llm-opts
                  {:settings-file "/nonexistent-faraday-settings.json"
                   :auth-file "/nonexistent-faraday-auth.json"}) true)]
   [#"^When I resolve the provider \"([^\"]+)\"$"
    (fn [alias] (let [opts (:llm-opts @ctx)
                      config (cfg/load-config opts)]
                  (swap! ctx assoc :llm-resolved
                         (cfg/resolve-provider config alias opts))
                  true))]
   [#"^Then the resolved provider type is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:provider-type (:llm-resolved @ctx)))
                     (str "provider-type: " (pr-str (:provider-type (:llm-resolved @ctx))))))]
   [#"^And the resolved base url is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:base-url (:llm-resolved @ctx)))
                     (str "base-url: " (pr-str (:base-url (:llm-resolved @ctx))))))]
   [#"^And the resolved model is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:model (:llm-resolved @ctx)))
                     (str "model: " (pr-str (:model (:llm-resolved @ctx))))))]])
