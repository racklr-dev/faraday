;; faraday.bdd.scheduler-steps — Gherkin step defs for the five work-scheduler
;; epics (spec/work_scheduler.feature, watches, router, feedback_loop, observability).
;; Spec-first: every step is a pending! stub — the honest "spec written, code not
;; written" state — so `make spec` counts them as stubbed, never undefined. The
;; verification lives in the @covered-by-writ writ specs; each step turns real when
;; its slice lands and the matching code exists.
(ns faraday.bdd.scheduler-steps
  (:require [tbd :as g]))

(def defs
 [
   [#"^And a generation is never both rewarded and quashed$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And a pause never loses the message$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And functions calling are visible$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And the bus bridge stores it durably$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And the chain enqueues to the next watch$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And the message folds into the run input$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And the message is writ-checked before enqueue$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^And the TUI shows things moving$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Given a running workflow emitting bus events$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Given a sealed generation that improved$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Given a watch manifest with a timer trigger$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Given the inbox holds a pending message$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Given the outbox holds a finished-run message$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then a generation is never both rewarded and quashed$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then a malformed message is refused$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then a pause never loses the message$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then a regression is quashed$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then functions calling are visible$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then it is rewarded by the delta$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the bus bridge stores it durably$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the chain enqueues to the next watch$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the console shows data types flowing$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the message folds into the run input$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the message is writ-checked before enqueue$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the router applies a rule first$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the TUI shows things moving$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the watch gate chooses to fire or sleep$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^Then the watch runs one bounded observe$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the bus receives inbox-enqueue$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the feedback loop judges$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the live projection streams the events$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the router decides$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the timer fires watch-fired$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the watch gate chooses to fire or sleep$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
   [#"^When the workflow wakes and drains the inbox$"
    (fn [] (g/pending! "spec-first: this step turns real when its slice's code lands"))]
  ])

