;; faraday.bdd.terminal-steps — Gherkin steps for the terminal-notification
;; contract (spec/terminal.feature). Every step drives a pure fn in
;; faraday.harness.terminal with events built by the real stream constructors —
;; no terminal, no host IO. The raw defs join faraday.bdd.steps' raw-defs via
;; reduce-into before its any-kw widening, so Given/When/Then/And all match on
;; the phrase alone.
(ns faraday.bdd.terminal-steps
  (:require [faraday.harness.stream :as stream]
            [faraday.harness.terminal :as term]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- events (real stream constructors, contract-validated shapes) -----------
   [#"^Given a completion event with text \"([^\"]+)\"$"
    (fn [t] (swap! ctx assoc :event (stream/completion t)) true)]
   [#"^Given an error event with message \"([^\"]+)\"$"
    (fn [m] (swap! ctx assoc :event (stream/error-event m)) true)]
   [#"^Given a text-chunk event with text \"([^\"]+)\"$"
    (fn [t] (swap! ctx assoc :event (stream/text-chunk t)) true)]
   [#"^Given a tool-call event for ([a-z_]+)$"
    (fn [name] (swap! ctx assoc :event (stream/tool-call-event name {})) true)]
   ;; -- notify-text / notify-title ---------------------------------------------
   [#"^When I take the notification text$"
    (fn [] (swap! ctx assoc :nt (term/notify-text (:event @ctx))) true)]
   [#"^When I take the notification title$"
    (fn [] (swap! ctx assoc :nti (term/notify-title (:event @ctx))) true)]
   [#"^Then the notification text is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:nt @ctx))
                     (str "notify text: " (pr-str (:nt @ctx)))) true)]
   [#"^And the notification text is nothing$"
    (fn [] (assert! (nil? (:nt @ctx))
                    (str "notify text should be nil: " (pr-str (:nt @ctx)))) true)]
   [#"^Then the notification text is nothing$"
    (fn [] (assert! (nil? (:nt @ctx))
                    (str "notify text should be nil: " (pr-str (:nt @ctx)))) true)]
   [#"^Then the notification title is \"([^\"]+)\"$"
    (fn [s] (assert! (= s (:nti @ctx))
                     (str "notify title: " (pr-str (:nti @ctx)))) true)]
   ;; -- notify-event! (the seam) --------------------------------------------------
   [#"^Given a fake notification seam$"
    (fn [] (let [seen (atom [])]
             (swap! ctx assoc :seen seen
                              :fake (fn [title body] (swap! seen conj [title body])))
             true))]
   [#"^When a completion event with text \"([^\"]+)\" arrives at the seam$"
    (fn [t] (term/notify-event! (stream/completion t) (:fake @ctx)) true)]
   [#"^When a text-chunk event with text \"([^\"]+)\" arrives at the seam$"
    (fn [t] (term/notify-event! (stream/text-chunk t) (:fake @ctx)) true)]
   [#"^Then the seam received \"([^\"]+)\" and \"([^\"]+)\"$"
    (fn [title body] (assert! (= [[title body]] @(:seen @ctx))
                              (str "seam: " (pr-str @(:seen @ctx)))) true)]
   [#"^Then the seam received nothing$"
    (fn [] (assert! (empty? @(:seen @ctx))
                    (str "seam should be silent: " (pr-str @(:seen @ctx)))) true)]])
