;; faraday.failure-test — deftests for faraday.agent.failure (the same behavior
;; the writ laws pin, expressed as clojure.test).
(ns faraday.failure-test
  (:require [faraday.agent.failure :as failure]
            [clojure.test :refer [deftest is]]
            [clojure.string :as str]))

(def err {:role :tool-result :status :error})
(def ok  {:role :tool-result :status :ok})
(def call {:role :tool-call :name "run_shell"})

(deftest failure-streak-counts-consecutive-errors
  (is (= 3 (failure/failure-streak [call err call err call err])))
  (is (= 0 (failure/failure-streak [])))
  (is (= 2 (failure/failure-streak [ok err err]))))

(deftest success-resets-but-tool-calls-do-not
  (is (= 1 (failure/failure-streak [err err ok err])))
  (is (= 2 (failure/failure-streak [err call err]))))

(deftest reflect-at-threshold-and-multiples
  (is (failure/should-reflect? 3 3))
  (is (failure/should-reflect? 6 3))
  (is (not (failure/should-reflect? 2 3)))
  (is (not (failure/should-reflect? 4 3)))
  (is (not (failure/should-reflect? 0 3))))

(deftest nudge-names-the-count
  (is (str/includes? (failure/reflection-nudge 3) "3 tool calls")))

(def summary (clojure.test/run-tests 'faraday.failure-test))
(println "failure_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
