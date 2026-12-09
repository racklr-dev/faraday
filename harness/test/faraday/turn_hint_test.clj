;; faraday.turn-hint-test — a clojure.test example pinning faraday.harness.turn/
;; egress-hint: the egress-denied -> HITL /allow mapping. A denied result must
;; carry the domain + port into the hitl-request and name the /allow command, so
;; the agent asks the operator instead of thrashing. Run:
;;   jolt run test/faraday/turn_hint_test.clj
(ns faraday.turn-hint-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [faraday.harness.turn :as turn]))

(deftest egress-hint-maps-denied-to-allow
  ;; denied -> hitl-request carries the domain + port
  (let [r (turn/egress-hint {:kind :egress-denied :domain "npmjs.org" :port 443})]
    (is (= {:kind :egress :domain "npmjs.org" :port 443} (:hitl-request r)))
    ;; the surfaced error names the exact /allow command
    (is (str/includes? (:error r) "/allow npmjs.org:443")))
  ;; a missing port defaults to 443 in the command
  (is (str/includes? (:error (turn/egress-hint {:kind :egress-denied
                                                :domain "example.com"}))
                     "/allow example.com:443")))

(deftest egress-hint-nil-for-non-egress
  ;; a non-egress result produces no HITL request (no false /allow prompt)
  (is (nil? (turn/egress-hint {:kind :ok :domain "x" :port 443})))
  (is (nil? (turn/egress-hint {:kind :fatal})))
  (is (nil? (turn/egress-hint nil))))

(let [s (clojure.test/run-tests 'faraday.turn-hint-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
