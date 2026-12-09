;; faraday.bdd.convergence-steps — Gherkin steps for the convergence guards
;; (spec/convergence.feature). Every step drives a pure fn in
;; faraday.harness.convergence on fixtures — no loop, no model, no host. The
;; raw defs join faraday.bdd.steps' raw-defs via reduce-into before its any-kw
;; widening, so Given/When/Then/And all match on the phrase alone.
(ns faraday.bdd.convergence-steps
  (:require [clojure.string :as str]
            [faraday.harness.convergence :as cg]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- progress-entry? [e] (:progress? e))

(def defs
  [;; -- converge-decision ----------------------------------------------------
   [#"^Given a no-progress streak of ([0-9]+)$"
    (fn [n] (swap! ctx assoc :streak (Integer/parseInt n)) true)]
   [#"^When I decide convergence with a read cap of ([0-9]+)$"
    (fn [m] (swap! ctx assoc :decision (cg/converge-decision (:streak @ctx) (Integer/parseInt m))) true)]
   [#"^Then the convergence decision is :([a-z]+)$"
    (fn [kw] (assert! (= (keyword kw) (:decision @ctx))
                      (str "decision: " (pr-str (:decision @ctx)))) true)]
   ;; -- converge-note ----------------------------------------------------------
   [#"^When I build the convergence note$"
    (fn [] (swap! ctx assoc :note (cg/converge-note (:streak @ctx))) true)]
   [#"^Then the note mentions ([0-9]+) tool calls$"
    (fn [n] (assert! (str/includes? (:note @ctx) (str n " tool calls"))
                     (str "note lacks the streak: " (pr-str (:note @ctx)))) true)]
   [#"^And the note tells the model to stop and give a final answer$"
    (fn [] (assert! (and (str/includes? (:note @ctx) "Stop")
                         (str/includes? (:note @ctx) "final answer"))
                    (str "note lacks stop/answer: " (pr-str (:note @ctx)))) true)]
   ;; -- dedup-decision ---------------------------------------------------------
   [#"^Given ([0-9]+) cached repeats of ([a-z_]+)$"
    (fn [n name] (swap! ctx assoc :repeats (Integer/parseInt n) :name name) true)]
   [#"^When I decide dedup with an escalate cap of ([0-9]+)$"
    (fn [k] (swap! ctx assoc :dd (cg/dedup-decision (:repeats @ctx) (Integer/parseInt k))) true)]
   [#"^Then the dedup decision is :([a-z]+)$"
    (fn [kw] (assert! (= (keyword kw) (:dd @ctx))
                      (str "dedup decision: " (pr-str (:dd @ctx)))) true)]
   [#"^And the dedup refusal note names ([a-z_]+)$"
    (fn [name] (let [note (cg/dedup-note (:repeats @ctx) name)]
                 (assert! (str/includes? note name)
                          (str "dedup note lacks the tool name: " (pr-str note)))
                 true))]
   ;; -- trailing-no-progress-streak ---------------------------------------------
   [#"^Given a transcript ending (.+)$"
    (fn [s] (let [kinds (map str/trim (str/split s #","))]
              (swap! ctx assoc :entries
                     (map (fn [k] {:role :tool-result :name k :progress? (= "mutate" k)}) kinds))
              true))]
   [#"^When I count the trailing no-progress streak$"
    (fn [] (swap! ctx assoc :computed (cg/trailing-no-progress-streak (:entries @ctx) progress-entry?)) true)]
   [#"^Then the no-progress streak is ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:computed @ctx))
                     (str "streak: " (pr-str (:computed @ctx)))) true)]])
