;; faraday.bdd.headless-steps — Gherkin steps for the headless-agent feature
;; (spec/headless.feature). Drives the pure headless pieces (route-tool,
;; task-prompt, final-answer), the shared agentic prompt
;; (faraday.harness.prompt/agentic-system), and the CLI command registry.
;; Hermetic: no model, no network. Joins steps.clj raw-defs via reduce-into.
(ns faraday.bdd.headless-steps
  (:require [clojure.string :as str]
            [faraday.harness.cli :as cli]
            [faraday.harness.headless :as headless]
            [faraday.harness.prompt :as prompt]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- route-tool ------------------------------------------------------------
   [#"^Given a chat tool name \"([^\"]+)\"$"
    (fn [name] (swap! ctx assoc :tool name) true)]
   [#"^When I resolve its route$"
    (fn [] (swap! ctx assoc :route (headless/route-tool (:tool @ctx))) true)]
   [#"^Then the route is :([a-z-]+)$"
    (fn [kw] (assert! (= (keyword kw) (:route @ctx))
                      (str "route: " (pr-str (:route @ctx)))) true)]
   ;; -- task-prompt ----------------------------------------------------------
   [#"^Given a board task with id \"([^\"]+)\", title \"([^\"]+)\", body \"([^\"]+)\"$"
    (fn [id title body]
      (swap! ctx assoc :task {:id id :title title :body body}) true)]
   [#"^When I frame the work order$"
    (fn [] (swap! ctx assoc :order (headless/task-prompt (:task @ctx))) true)]
   [#"^Then the work order is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:order @ctx))
                     (str "work order: " (pr-str (:order @ctx)))) true)]
   ;; -- final-answer ----------------------------------------------------------
   [#"^Given a render state whose last assistant message is \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :state (atom {:messages [{:role :assistant :content s}]})) true)]
   [#"^Given a render state with no assistant message$"
    (fn [] (swap! ctx assoc :state (atom {:messages []})) true)]
   [#"^And an empty action list$"
    (fn [] (swap! ctx assoc :actions []) true)]
   [#"^And an action list ending in a done \"([^\"]+)\"$"
    (fn [s] (swap! ctx assoc :actions [{:tool-call {:name "board"}} {:done s}]) true)]
   [#"^When I extract the final answer$"
    (fn [] (swap! ctx assoc :answer (headless/final-answer (:state @ctx) (:actions @ctx))) true)]
   [#"^Then the final answer is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:answer @ctx))
                     (str "final answer: " (pr-str (:answer @ctx)))) true)]
   ;; -- the shared agentic prompt ---------------------------------------------
   [#"^Given the shared agentic system prompt$"
    (fn [] (swap! ctx assoc :sys prompt/agentic-system) true)]
   [#"^Then it tells the agent to carry the work order out end-to-end with tools$"
    (fn [] (assert! (str/includes? (:sys @ctx) "carry it out end-to-end with tools")
                    "the prompt lacks the end-to-end instruction") true)]
   [#"^And it invites batching independent tool calls$"
    (fn [] (assert! (str/includes? (:sys @ctx) "a batch of independent tool calls")
                    "the prompt lacks the batching invitation") true)]
   ;; -- the CLI registry ------------------------------------------------------
   [#"^Given the faraday command registry$"
    (fn [] (swap! ctx assoc :cmds cli/commands) true)]
   [#"^Then the command list includes ([a-z-]+)$"
    (fn [name] (assert! (some #(= name (:name %)) (:cmds @ctx))
                        (str "command list lacks " name)) true)]])
