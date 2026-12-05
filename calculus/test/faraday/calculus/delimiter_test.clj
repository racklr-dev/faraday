;; faraday.calculus.delimiter-test — deftests for march delimiter_safety.
(ns faraday.calculus.delimiter-test
  (:require [faraday.calculus.delimiter :as d]
            [clojure.test :refer [deftest is]]))

(deftest injection-check
  (is (d/injection-free? "hello"))
  (is (not (d/injection-free? (str "x" d/open-delimiter "y"))))
  (is (not (d/injection-free? (str "x" d/close-delimiter "y")))))

(deftest strip-removes-both-markers
  (is (= "abc" (d/strip-delimiters (str d/open-delimiter "abc" d/close-delimiter)))))

(deftest wrap-fences-and-strips
  (let [w (d/wrap-reference "data")]
    (is (clojure.string/starts-with? w d/open-delimiter))
    (is (clojure.string/ends-with? w d/close-delimiter)))
  (is (= (str d/open-delimiter "\n" "data" "\n" d/close-delimiter)
         (d/wrap-reference "data")))
  ;; a smuggled marker is stripped before fencing
  (is (not (clojure.string/includes?
            (d/wrap-reference (str d/open-delimiter "x" d/close-delimiter))
            (str d/open-delimiter "x" d/close-delimiter)))))

(def summary (clojure.test/run-tests 'faraday.calculus.delimiter-test))
(println "delimiter_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
