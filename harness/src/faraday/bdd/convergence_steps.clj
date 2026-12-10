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
                     (str "streak: " (pr-str (:computed @ctx)))) true)]
   ;; -- stall-action ------------------------------------------------------------
   [#"^Given a stall decision context progressed ([a-z]+) streak ([0-9]+) nudges ([0-9]+)$"
    (fn [prog n k] (swap! ctx assoc :progressed? (= "true" prog)
                                      :streak (Integer/parseInt n)
                                      :nudges (Integer/parseInt k)) true)]
   [#"^When I decide the stall action with a max stall of ([0-9]+)$"
    (fn [m] (swap! ctx assoc :sa (cg/stall-action (:progressed? @ctx) (:streak @ctx)
                                                  (Integer/parseInt m) (:nudges @ctx)
                                                  cg/default-stall-escapes)) true)]
   [#"^Then the stall action is :([a-z]+)$"
    (fn [kw] (assert! (= (keyword kw) (:sa @ctx))
                      (str "stall action: " (pr-str (:sa @ctx)))) true)]
   ;; -- stall-nudge-note ----------------------------------------------------------
   [#"^When I build the stall nudge note$"
    (fn [] (swap! ctx assoc :snote (cg/stall-nudge-note (:streak @ctx))) true)]
   [#"^Then the stall nudge note names ([0-9]+) idle calls$"
    (fn [n] (assert! (str/includes? (:snote @ctx) (str n " more calls"))
                     (str "stall nudge lacks the streak: " (pr-str (:snote @ctx)))) true)]
   [#"^And the stall nudge note tells the agent to make the edit$"
    (fn [] (assert! (and (str/includes? (:snote @ctx) "STOP reading")
                         (str/includes? (:snote @ctx) "make the edit"))
                    (str "stall nudge lacks the demand: " (pr-str (:snote @ctx)))) true)]
   ;; -- force-final-text ---------------------------------------------------------
   ;; fixture steps hardcode the model's reply: the point is the fn's extraction,
   ;; not the transport.
   [#"^Given the model gave a done answer$"
    (fn [] (swap! ctx assoc :action {:done "the fix is in file.clj"} :resp nil) true)]
   [#"^Given the model gave a plain text answer$"
    (fn [] (swap! ctx assoc :action nil :resp "here is what I found") true)]
   [#"^Given the model disobeyed by calling ([a-z_]+)$"
    (fn [name] (swap! ctx assoc :action {:tool-call {:name name}} :resp nil) true)]
   [#"^When I take the force-final text$"
    (fn [] (swap! ctx assoc :ft (cg/force-final-text (:action @ctx) (:resp @ctx))) true)]
   [#"^Then the force-final text is the done answer$"
    (fn [] (assert! (= "the fix is in file.clj" (:ft @ctx))
                    (str "force-final text: " (pr-str (:ft @ctx)))) true)]
   [#"^Then the force-final text is the plain reply$"
    (fn [] (assert! (= "here is what I found" (:ft @ctx))
                    (str "force-final text: " (pr-str (:ft @ctx)))) true)]
   [#"^Then the force-final text is nothing$"
    (fn [] (assert! (nil? (:ft @ctx))
                    (str "force-final text should be nil: " (pr-str (:ft @ctx)))) true)]
   ;; -- disobedience-note ---------------------------------------------------------
   [#"^When I build the disobedience note$"
    (fn [] (swap! ctx assoc :dnote (cg/disobedience-note (:action @ctx))) true)]
   [#"^Then the disobedience note names ([a-z_]+)$"
    (fn [name] (assert! (str/includes? (:dnote @ctx) name)
                        (str "disobedience note lacks the tool name: " (pr-str (:dnote @ctx)))) true)]
   [#"^And the disobedience note says the task is left open$"
    (fn [] (assert! (str/includes? (:dnote @ctx) "left open")
                    (str "disobedience note lacks the open-task statement: " (pr-str (:dnote @ctx)))) true)]
   ;; -- rescue-decision ------------------------------------------------------------
   [#"^Given a rescue at depth ([0-9]+)$"
    (fn [d] (swap! ctx assoc :rdepth (Integer/parseInt d)) true)]
   [#"^And a rescue call is configured$"
    (fn [] (swap! ctx assoc :rcall? true) true)]
   [#"^And no rescue call is configured$"
    (fn [] (swap! ctx assoc :rcall? false) true)]
   [#"^When I decide the rescue$"
    (fn [] (swap! ctx assoc :rd (cg/rescue-decision (:rdepth @ctx) (boolean (:rcall? @ctx)))) true)]
   [#"^Then the rescue decision is :([a-z]+)$"
    (fn [kw] (assert! (= (keyword kw) (:rd @ctx))
                      (str "rescue decision: " (pr-str (:rd @ctx)))) true)]
   ;; -- corrective-brief -------------------------------------------------------------
   [#"^Given a corrective brief for :([a-z-]+) with diagnosis ([0-9]+)$"
    (fn [g n] (swap! ctx assoc :guard (keyword g) :diag (Integer/parseInt n)) true)]
   [#"^When I build the brief$"
    (fn [] (swap! ctx assoc :brief (cg/corrective-brief (:guard @ctx) (:diag @ctx))) true)]
   [#"^Then the brief names ([0-9]+) calls$"
    (fn [n] (assert! (str/includes? (:brief @ctx) (str n " calls"))
                     (str "brief lacks the diagnosis: " (pr-str (:brief @ctx)))) true)]
   [#"^And the brief says the reading phase is over$"
    (fn [] (assert! (str/includes? (:brief @ctx) "reading phase is over")
                    (str "brief lacks the demand: " (pr-str (:brief @ctx)))) true)]
   [#"^Then the brief says finish the work$"
    (fn [] (assert! (str/includes? (:brief @ctx) "Finish the work")
                    (str "brief lacks the demand: " (pr-str (:brief @ctx)))) true)]
   ;; -- default-rescue-turns ----------------------------------------------------------
   [#"^When I read the default rescue turns$"
    (fn [] (swap! ctx assoc :rt cg/default-rescue-turns) true)]
   [#"^Then the default rescue turns is ([0-9]+)$"
    (fn [n] (assert! (= (Integer/parseInt n) (:rt @ctx))
                     (str "rescue turns: " (pr-str (:rt @ctx)))) true)]])
