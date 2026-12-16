;; faraday.seal-core-test — deftests for the pure seal-policy core.
(ns faraday.seal-core-test
  (:require [faraday.harness.seal-core :as sc]
            [clojure.test :refer [deftest is testing]]))

(deftest run-metrics-measures-tokens-per-call
  (is (= {:tool-calls 2 :tokens 100 :tokens-per-call 50}
         (sc/run-metrics {:transcript [{:role :tool-call} {:role :tool-call}]
                          :usage {:total_tokens 100}})))
  (is (nil? (:tokens-per-call (sc/run-metrics {:transcript []})))))

(deftest regressed-compares-tokens-per-call
  (is (false? (sc/regressed? nil {:tokens-per-call 50})))
  (is (false? (sc/regressed? {:tokens-per-call 50} {:tokens-per-call 40})))
  (is (true? (sc/regressed? {:tokens-per-call 40} {:tokens-per-call 50}))))

(deftest judge-chain-rewards-and-quashes
  (let [r (sc/judge-chain [{:n 1 :metrics {:tokens-per-call 50}}
                           {:n 2 :metrics {:tokens-per-call 40}}] [])]
    (is (= {2 10} (:rewards r)))
    (is (empty? (:quashes r))))
  (is (= {2 10} (:quashes (sc/judge-chain [{:n 1 :metrics {:tokens-per-call 40}}
                                           {:n 2 :metrics {:tokens-per-call 50}}] []))))
  (is (= {3 1} (:quashes (sc/judge-chain [] [3])))))
