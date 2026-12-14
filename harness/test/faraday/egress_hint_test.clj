;; egress-hint: maps an egress-denied exec result to a HITL request instead of a
;; bare retryable error (improvement 4f01bd1e6627). Spec'd in spec/turn.feature.
(ns faraday.egress-hint-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [faraday.harness.turn :as turn]))

(deftest egress-hint-maps-denied-result-to-hitl-request
  (let [hint (turn/egress-hint {:kind :egress-denied
                                :domain "api.example.com"
                                :port 443})]
    (is (some? hint))
    (is (= {:kind :egress :domain "api.example.com" :port 443}
           (:hitl-request hint)))
    (is (str/includes? (:error hint) "api.example.com"))
    (is (str/includes? (:error hint) "443"))
    (is (str/includes? (:error hint) "/allow"))))

(deftest egress-hint-passes-through-non-egress-result
  (is (nil? (turn/egress-hint {:kind :ok :status :success})))
  (is (nil? (turn/egress-hint {:kind :error :error "boom"}))))