;; faraday.ensemble-egress-test — clojure.test examples pinning
;; faraday.ensemble.egress/egress-denied?: the concrete regression cases. The
;; DNS gate sinkholes a non-allow-listed host to 0.0.0.0, so curl fails at
;; connect (not at resolve) — that exact signature must classify as egress-denied.
;; Run: jolt run test/faraday/ensemble_egress_test.clj
(ns faraday.ensemble-egress-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.ensemble.egress :as egress]))

(deftest egress-denied-detects-sinkhole-connect-failure
  (is (egress/egress-denied?
       {:exit 7 :stdout ""
        :stderr "curl: (7) Failed to connect to jamesmunsch.github.io port 443 after 1 ms: Could not connect to server"})))

(deftest egress-denied-false-on-success-and-non-network
  (is (not (egress/egress-denied? {:exit 0 :stdout "ok" :stderr ""})))
  (is (not (egress/egress-denied? {:exit 1 :stdout "" :stderr "syntax error near unexpected token"}))))

(let [s (clojure.test/run-tests 'faraday.ensemble-egress-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
