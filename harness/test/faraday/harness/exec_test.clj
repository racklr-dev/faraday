;; faraday.harness.exec-test — pin the run_shell guard's read-only pipeline
;; policy: cat|head and find|head are safe (allowed), sh -c wrapping a read-only
;; pipeline is allowed, whole-file cat is refused with a read_file suggestion,
;; and shell redirection to a file stays refused.
(ns faraday.harness.exec-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [faraday.harness.guard :as guard]))

(def ^:private claimed-transcript
  "A transcript showing a task claimed in_progress, so shell rules (not the
  unclaimed-work gate) are what a verdict reflects."
  [{:role :tool-call :name "task_set_status" :args {:status "in_progress" :id 1}}
   {:role :tool-result :name "task_set_status" :status :ok}])

(defn- verdict [argv]
  (guard/verdict {:name "run_shell" :args {:argv argv}} claimed-transcript))

(defn- verdict-unclaimed [argv]
  (guard/verdict {:name "run_shell" :args {:argv argv}} []))

(deftest guard-allows-cat-piped-to-head
  (doseq [argv [["cat" "deps.edn" "|" "head" "-60"]
                ["cat" "file.txt" "|" "head" "-n" "20"]
                ["cat" "log.txt" "|" "head"]]]
    (is (nil? (verdict argv)) (str "should allow: " (pr-str argv)))))

(deftest guard-allows-find-piped-to-head
  (is (nil? (verdict ["find" "~/.m2" "~/.gitlibs" "/nix/store" "-path" "*jolt*gherkin*" "2>/dev/null" "|" "head"]))))

(deftest guard-allows-sh-c-read-only-pipeline
  (is (nil? (verdict ["sh" "-c" "cd /home/jm/projects/jolt/faraday && cat deps.edn | head -60"]))))

(deftest guard-refuses-whole-file-cat
  (let [r (verdict ["cat" "deps.edn"])]
    (is (string? r))
    (is (re-find #"read_file" r))))

(deftest guard-refuses-shell-redirection
  ;; redirection is :kind :mutating — refused when no task is claimed
  (is (string? (verdict-unclaimed ["cat" "deps.edn" ">" "out.txt"]))))

(deftest guard-refuses-bare-curl
  (let [r (verdict ["curl" "https://example.com"])]
    (is (string? r))
    (is (str/includes? r "webfetch"))))

(deftest guard-refuses-wget-and-nc
  (is (str/includes? (verdict ["wget" "https://example.com"]) "webfetch"))
  (is (str/includes? (verdict ["nc" "example.com" "443"]) "webfetch")))

(let [s (clojure.test/run-tests 'faraday.harness.exec-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
