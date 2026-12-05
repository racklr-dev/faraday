;; faraday.scan-test — deftests for faraday.harness.scan (the same behavior
;; the writ laws and spec/scan.feature pin, expressed as clojure.test is forms).
(ns faraday.scan-test
  (:require [faraday.harness.scan :as scan]
            [clojure.test :refer [deftest is]]))

(deftest outline-maps-top-level-forms
  (is (= [{:head "ns" :name "foo.bar" :start 1 :end 1}
          {:head "defn" :name "baz" :start 2 :end 2}]
         (scan/outline-forms "(ns foo.bar)\n(defn baz [x] (+ x 1))\n"))))

(deftest scanner-tolerates-strings-comments-chars-regex
  (is (= [{:head "def" :name "s" :start 1 :end 1}]
         (scan/outline-forms "(def s \"(defn fake [x] x)\")\n")))
  (is (= [{:head "defn" :name "real" :start 2 :end 2}]
         (scan/outline-forms "; (defn fake [x] x)\n(defn real [x] x)\n")))
  (is (= [{:head "def" :name "r" :start 1 :end 1}
          {:head "def" :name "c" :start 2 :end 2}]
         (scan/outline-forms "(def r #\"\\)\")\n(def c \\( )\n"))))

(deftest multi-line-body-spans-to-end-line
  (is (= [{:head "defn" :name "f" :start 1 :end 4}]
         (scan/outline-forms "(defn f [x]\n  (let [y (inc x)\n        z {:a y}]\n    (+ y z)))\n"))))

(deftest grep-returns-matching-lines
  (is (= [{:line 2 :text "the middle"}]
         (scan/grep-lines "first\nthe middle\nlast\n" "middle")))
  (is (= [] (scan/grep-lines "aaa\nbbb\n" "zzz")))
  (is (= [{:line 1 :text "axb"}] (scan/grep-lines "axb\n" "a.b"))))

(def summary (clojure.test/run-tests 'faraday.scan-test))
(println "scan_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
