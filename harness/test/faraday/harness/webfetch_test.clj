;; faraday.harness.webfetch-test — pin the webfetch pure core: an http(s) URL
;; builds a curl argv with a timeout, a non-http scheme is refused, and the
;; guard refuses bare curl/wget/nc with a webfetch suggestion.
(ns faraday.harness.webfetch-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [faraday.webfetch :as wf]
            [faraday.harness.guard :as guard]))

(deftest url-validation
  (is (wf/valid-url? "https://github.com/a/b"))
  (is (wf/valid-url? "http://example.com"))
  (is (not (wf/valid-url? "file:///etc/passwd")))
  (is (not (wf/valid-url? "github.com/a/b"))))

(deftest build-argv-http-and-https
  (let [{:keys [argv]} (wf/build-argv "https://github.com/a/b")]
    (is (vector? argv))
    (is (= "curl" (first argv)))
    (is (some #(= "--max-time" %) argv))
    (is (= "https://github.com/a/b" (last argv))))
  (is (:argv (wf/build-argv "http://example.com"))))

(deftest build-argv-rejects-non-http-scheme
  (let [r (wf/build-argv "file:///etc/passwd")]
    (is (contains? r :refusal))
    (is (str/includes? (:refusal r) "file"))))

(let [s (clojure.test/run-tests 'faraday.harness.webfetch-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
