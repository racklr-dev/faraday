;; faraday.shutdown-test — the deftest proof for faraday.harness.shutdown/leaked.
(ns faraday.shutdown-test
  (:require [faraday.harness.shutdown :as sd]
            [clojure.test :refer [deftest is]]))

(deftest clean-exit-leaks-nothing
  (is (empty? (sd/leaked [:sampler] [:sampler])))
  (is (empty? (sd/leaked [:sampler :gateway] [:sampler :gateway]))))

(deftest unstopped-resource-is-a-leak
  (is (= [:gateway] (sd/leaked [:sampler :gateway] [:sampler])))
  (is (= [:sampler] (sd/leaked [:sampler] []))))
