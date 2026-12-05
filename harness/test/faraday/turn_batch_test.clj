;; faraday.turn-batch-test — the multi-tool batch fan-out: run-batch executes
;; each item concurrently and returns the per-item seqs flattened in item order.
(ns faraday.turn-batch-test
  (:require [faraday.harness.turn :as turn]
            [clojure.test :refer [deftest is]]))

(deftest run-batch-fans-out-concurrently
  (let [sleep-ms 300
        f (fn [x] (Thread/sleep sleep-ms) [x (* x x)])
        t0 (System/nanoTime)
        r (turn/run-batch f [2 3 4])
        ms (long (/ (- (System/nanoTime) t0) 1000000.0))]
    ;; ordered + flattened: each item yields [x x²]
    (is (= [2 4 3 9 4 16] r))
    ;; concurrent: 3 x 300ms serial is ~900ms; overlap lands well under 700ms
    (is (< ms 700) (str "took " ms "ms — batch did not overlap"))))

(def summary (clojure.test/run-tests 'faraday.turn-batch-test))
(println "turn_batch_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
