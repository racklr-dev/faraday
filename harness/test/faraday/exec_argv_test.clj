;; oversized-argv-guard: the E2BIG preflight (improvement 1eec49f235e1). An argv
;; carrying a huge inline payload must be refused BEFORE spawn, with guidance to
;; write the payload to /tmp and pass it by reference (curl --data-binary @file).
(ns faraday.exec-argv-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.string :as str]
            [faraday.harness.exec :as exec]))

(deftest oversized-argv-guard-refuses-huge-inline-payload
  (let [big (apply str (repeat 200000 "x"))]
    (let [msg (exec/oversized-argv-guard ["curl" big])]
      (is (string? msg))
      (is (str/includes? msg "E2BIG"))
      (is (str/includes? msg "/tmp"))
      (is (str/includes? msg "by reference")))))

(deftest oversized-argv-guard-allows-normal-argv
  (is (nil? (exec/oversized-argv-guard ["git" "status"])))
  (is (nil? (exec/oversized-argv-guard ["curl" "https://example.com"]))))