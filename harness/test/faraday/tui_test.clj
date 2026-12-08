;; faraday.tui-test — pin the TUI tool-call-line path shortening: long paths
;; collapse to the last three directory components + filename with an ellipsis,
;; short paths are untouched, and shortening never hides the tool name, status,
;; exit code, or line count.
(ns faraday.tui-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.tui :as tui]))

(def long-examples
  [["/home/alice/projects/faraday/src/faraday/harness/cli.clj" "…/src/faraday/harness/cli.clj"]
   ["/tmp/a/b/c/d/e.txt" "…/b/c/d/e.txt"]
   ["relative/a/b/c/d/file.txt" "…/b/c/d/file.txt"]])

(def short-examples
  [["a/b/c/file.txt" "a/b/c/file.txt"]
   ["a/b/file.txt" "a/b/file.txt"]
   ["file.txt" "file.txt"]
   ["/a/b/c/file.txt" "/a/b/c/file.txt"]])

(deftest tool-call-line-shortens-long-paths
  (doseq [[path displayed] long-examples]
    (is (= displayed (tui/shorten-path path)))
    (is (not (clojure.string/includes? (tui/tool-call-line {:tool "read_file" :path path}) path)))))

(deftest tool-call-line-keeps-short-paths
  (doseq [[path displayed] short-examples]
    (is (= displayed (tui/shorten-path path)))))

(deftest tool-call-line-keeps-metadata
  (let [line (tui/tool-call-line
              {:tool "read_file"
               :path "/home/alice/projects/faraday/src/faraday/harness/cli.clj"
               :status "ok" :exit "0" :lines "23"})]
    (is (clojure.string/includes? line "…/src/faraday/harness/cli.clj"))
    (is (clojure.string/includes? line "read_file"))
    (is (clojure.string/includes? line "ok"))
    (is (clojure.string/includes? line "exit 0"))
    (is (clojure.string/includes? line "23 lines"))))

(let [s (clojure.test/run-tests 'faraday.tui-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
