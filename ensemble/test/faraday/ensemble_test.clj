;; faraday.ensemble-test — the deftest proof for faraday.ensemble/egress-pairs.
(ns faraday.ensemble-test
  (:require [faraday.ensemble.egress :as e]
            [clojure.test :refer [deftest is]]))

(deftest egress-pairs-cross-product
  (is (= [{:domain "github.com" :port 80} {:domain "github.com" :port 443}
          {:domain "pypi.org" :port 80}     {:domain "pypi.org" :port 443}]
         (e/egress-pairs {:allow-domains ["github.com" "pypi.org"]
                          :allow-ports [80 443]})))
  (is (= [] (e/egress-pairs {:allow-domains ["github.com"] :allow-ports []})))
  (is (= [] (e/egress-pairs {:allow-domains [] :allow-ports [443]})))
  (is (= [] (e/egress-pairs nil))))
