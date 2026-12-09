;; faraday.bdd.ensemble-steps — Gherkin steps for the two egress scenarios in
;; spec/ensemble.feature. They drive the two pure classifiers their
;; @covered-by-test deftests pin: faraday.ensemble.egress/egress-denied? (a
;; sinkholed connect-failure is egress-denied; success/non-network are not) and
;; faraday.harness.turn/egress-hint (an egress-denied result maps to a HITL
;; /allow request; a non-egress result maps to nil). Hermetic: no sandbox.
(ns faraday.bdd.ensemble-steps
  (:require [clojure.string :as str]
            [faraday.ensemble.egress :as egress]
            [faraday.harness.turn :as turn]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- scenario 1: egress-denied? classification ----------------------------
   [#"^Given an exec result whose curl failed to connect after 1 ms$"
    (fn [] (swap! ctx assoc :res {:exit 7 :stdout ""
                                  :stderr "curl: (7) Failed to connect to jamesmunsch.github.io port 443 after 1 ms: Could not connect to server"})
      true)]
   [#"^When I classify it as egress-denied$"
    (fn [] (swap! ctx assoc :denied (egress/egress-denied? (:res @ctx))) true)]
   [#"^Then it is egress-denied$"
    (fn [] (assert! (:denied @ctx)
                    "the sinkhole connect-failure was not classified egress-denied")
      true)]
   [#"^And a success or non-network failure is not egress-denied$"
    (fn [] (assert! (not (egress/egress-denied? {:exit 0 :stdout "ok" :stderr ""}))
                    "a success was classified egress-denied")
      (assert! (not (egress/egress-denied? {:exit 1 :stdout ""
                                            :stderr "syntax error near unexpected token"}))
               "a non-network failure was classified egress-denied")
      true)]
   ;; -- scenario 2: egress-denied -> HITL /allow ------------------------------
   [#"^Given an exec result that is egress-denied for ([^ ]+) on port ([0-9]+)$"
    (fn [domain port]
      (swap! ctx assoc :res {:kind :egress-denied :domain domain
                             :port (Integer/parseInt port)})
      true)]
   [#"^When I map it to a hitl request$"
    (fn [] (swap! ctx assoc :hint (turn/egress-hint (:res @ctx))) true)]
   [#"^Then the request carries domain ([^ ]+) and port ([0-9]+)$"
    (fn [domain port]
      (let [hr (:hitl-request (:hint @ctx))]
        (assert! (and (= domain (:domain hr))
                      (= (Integer/parseInt port) (:port hr)))
                 (str "hitl-request domain/port: " (pr-str hr)))
        true))]
   [#"^And the error names the /allow ([^ ]+):([0-9]+) command$"
    (fn [domain port]
      (assert! (str/includes? (:error (:hint @ctx)) (str "/allow " domain ":" port))
               (str "error lacks the /allow command: " (pr-str (:error (:hint @ctx)))))
      true)]
   [#"^And a non-egress result produces no hitl request$"
    (fn [] (assert! (nil? (turn/egress-hint {:kind :ok :domain "x" :port 443}))
                    "a non-egress ok result produced a hitl request")
      (assert! (nil? (turn/egress-hint {:kind :fatal}))
               "a fatal result produced a hitl request")
      (assert! (nil? (turn/egress-hint nil))
               "a nil result produced a hitl request")
      true)]])
