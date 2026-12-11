;; faraday.bdd.harness-steps — Gherkin step defs for the two harness seams whose
;; scenarios had none: the turn loop's egress hint (spec/turn.feature) and the
;; exec dump-guard's argv ceiling (spec/exec.feature). Both call the real
;; functions — faraday.harness.turn/egress-hint and
;; faraday.harness.exec/oversized-argv-guard — with no VM and no network.
;;   Run: make spec
(ns faraday.bdd.harness-steps
  (:require [clojure.string :as str]
            [faraday.harness.turn :as turn]
            [faraday.harness.exec :as exec]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ctx (atom {}))

(def raw-defs
  [;; ---- turn: the egress-denied -> HITL /allow mapping ----
   [#"^Given an egress-denied result (.+)$"
    (fn [edn] (swap! ctx assoc :result (read-string edn)) true)]

   [#"^When egress-hint maps it$"
    (fn [] (swap! ctx assoc :hint (turn/egress-hint (:result @ctx))) true)]

   [#"^Then the result carries :hitl-request (.+)$"
    (fn [edn]
      (assert! (= (read-string edn) (:hitl-request (:hint @ctx)))
               (str "hitl-request is " (pr-str (:hitl-request (:hint @ctx)))))
      true)]

   [#"^And the error names the denied domain and port with a next step$"
    (fn []
      (let [r (:result @ctx) err (str (:error (:hint @ctx)))]
        (assert! (and (str/includes? err (:domain r))
                      (str/includes? err (str ":" (:port r 443)))
                      (str/includes? err "/allow"))
                 (str "the surfaced error omits the next step: " err))))]

   [#"^And a non-egress result passes through unchanged$"
    (fn [] (assert! (nil? (turn/egress-hint {:kind :ok :domain "example.com" :port 443}))
                    "a non-egress result was turned into an HITL request"))]

   ;; ---- exec: the argv ceiling that refuses E2BIG before spawn ----
   [#"^Given an argv carrying a (.+) KiB inline string$"
    (fn [kib]
      (swap! ctx assoc :argv ["curl" "--data-binary"
                              (apply str (repeat (* 1024 (Long/parseLong kib)) "x"))])
      true)]

   [#"^When the exec seam checks it against the (.+) KiB ceiling$"
    (fn [_] (swap! ctx assoc :guard (exec/oversized-argv-guard (:argv @ctx))) true)]

   [#"^Then it is refused with E2BIG guidance to write the payload to /tmp and pass it by reference$"
    (fn []
      (let [m (str (:guard @ctx))]
        (assert! (and (str/includes? m "E2BIG")
                      (str/includes? m "/tmp")
                      (str/includes? m "by reference"))
                 (str "the refusal omits the by-reference guidance: " m))))]

   [#"^And an argv within the ceiling produces no guard message$"
    (fn [] (assert! (nil? (exec/oversized-argv-guard ["git" "status"]))
                    "a normal argv was refused by the ceiling"))]])

(def defs raw-defs)
