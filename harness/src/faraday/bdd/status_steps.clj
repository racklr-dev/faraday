;; faraday.bdd.status-steps — Gherkin steps for the status-line feature
;; (spec/status.feature). Drives the pure faraday.harness.status derivation:
;; tool-phase (verb + target per tool) and status-phase (thinking outranks the
;; last tool-call, else working). Hermetic: no TUI, no model. Joins steps.clj
;; raw-defs via reduce-into before any-kw widening.
(ns faraday.bdd.status-steps
  (:require [clojure.edn :as edn]
            [faraday.harness.status :as st]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- tool-phase ------------------------------------------------------------
   [#"^Given a read_file tool call for \"([^\"]+)\"$"
    (fn [p] (swap! ctx assoc :name "read_file" :args {:path p}) true)]
   [#"^Given a run_shell tool call for (.+)$"
    (fn [argv] (swap! ctx assoc :name "run_shell" :args {:argv (edn/read-string argv)}) true)]
   [#"^When I derive the tool phase$"
    (fn [] (swap! ctx assoc :phase (st/tool-phase (:name @ctx) (:args @ctx))) true)]
   [#"^Then the phase is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:phase @ctx)) (str "phase: " (pr-str (:phase @ctx)))) true)]
   ;; -- status-phase ------------------------------------------------------------
   [#"^Given a render state thinking \"([^\"]+)\" after a read_file of \"([^\"]+)\"$"
    (fn [think path]
      (swap! ctx assoc :state {:thinking think
                               :messages [{:role :tool-call :name "read_file" :args {:path path}}]})
      true)]
   [#"^Given a render state with no thinking and a last tool-call edit_file of \"([^\"]+)\"$"
    (fn [path]
      (swap! ctx assoc :state {:messages [{:role :tool-call :name "edit_file" :args {:path path}}]})
      true)]
   [#"^Given a render state answering \"([^\"]+)\" with no thinking$"
    (fn [answer] (swap! ctx assoc :state {:answer answer :messages []}) true)]
   [#"^Given a render state with only a user message$"
    (fn [] (swap! ctx assoc :state {:messages [{:role :user :content "go"}]}) true)]
   [#"^When I derive the status phase$"
    (fn [] (swap! ctx assoc :sphase (st/status-phase (:state @ctx))) true)]
   [#"^Then the status phase is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:sphase @ctx)) (str "status phase: " (pr-str (:sphase @ctx)))) true)]
   ;; -- terminal-title: the tab title, dirge's grammar -------------------------
   [#"^Given an idle render state$"
    (fn [] (swap! ctx assoc :state {:busy? false :messages []} :dialog nil) true)]
   [#"^Given a render state thinking \"([^\"]+)\"$"
    (fn [think] (swap! ctx assoc :state {:busy? true :thinking think} :dialog nil) true)]
   [#"^Given a render state answering \"([^\"]+)\"$"
    (fn [answer] (swap! ctx assoc :state {:busy? true :answer answer} :dialog nil) true)]
   [#"^Given a render state with a live read_file of \"([^\"]+)\"$"
    (fn [path]
      (swap! ctx assoc :state {:busy? true
                               :messages [{:role :tool-call :name "read_file" :args {:path path}}]}
                      :dialog nil)
      true)]
   [#"^Given a busy render state with only a user message$"
    (fn [] (swap! ctx assoc :state {:busy? true :messages [{:role :user :content "go"}]} :dialog nil) true)]
   [#"^Given a render state with an error \"([^\"]+)\"$"
    (fn [msg] (swap! ctx assoc :state {:busy? false :error msg} :dialog nil) true)]
   [#"^Given an open confirm dialog over \"([^\"]+)\"$"
    (fn [msg] (swap! ctx assoc :dialog {:kind :confirm :message msg}) true)]
   [#"^When I derive the tab title$"
    (fn [] (swap! ctx assoc :ttitle (st/terminal-title (:state @ctx) (:dialog @ctx))) true)]
   [#"^Then the tab title is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:ttitle @ctx)) (str "tab title: " (pr-str (:ttitle @ctx)))) true)]])
