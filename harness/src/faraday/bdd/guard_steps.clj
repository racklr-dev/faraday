;; faraday.bdd.guard-steps — Gherkin steps for the run_shell guard feature
;; (spec/tool_cat.feature) and the webfetch guard scenarios
;; (spec/webfetch.feature). Both drive faraday.harness.guard/verdict against a
;; CLAIMED transcript — the same context exec_test uses — so the verdict
;; reflects the shell rules (bare curl/wget/nc, whole-file cat, redirection)
;; rather than the unclaimed-work gate. Hermetic: no command is really executed.
(ns faraday.bdd.guard-steps
  (:require [clojure.string :as str]
            [faraday.harness.guard :as guard]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def claimed-transcript
  "A transcript showing a task claimed in_progress, so shell rules drive the
  verdict — mirrors faraday.harness.exec-test's claimed context."
  [{:role :tool-call :name "task_set_status" :args {:status "in_progress" :id 1}}
   {:role :tool-result :name "task_set_status" :status :ok}])

(def defs
  [;; -- shared shell-guard steps ------------------------------------------------
   [#"^Given a policy context$"
    (fn [] (swap! ctx assoc :entries claimed-transcript) true)]
   [#"^Given an unclaimed guard context$"
    (fn [] (swap! ctx assoc :entries []) true)]
   [#"^When the agent runs \"([^\"]+)\"$"
    (fn [cmd]
      (let [argv (vec (str/split cmd #"\s+"))
            v (guard/verdict {:name "run_shell" :args {:argv argv}} (:entries @ctx))]
        (swap! ctx assoc :argv argv :verdict v)
        true))]
   [#"^Then run_shell is allowed$"
    (fn [] (assert! (nil? (:verdict @ctx))
                    (str "expected allow, verdict: " (pr-str (:verdict @ctx))))
             true)]
   [#"^Then run_shell is refused$"
    (fn [] (assert! (string? (:verdict @ctx))
                    (str "expected refusal, verdict: " (pr-str (:verdict @ctx))))
             true)]
   [#"^And the command executes$"
    (fn [] (assert! (seq (:argv @ctx)) "the command argv is empty") true)]
   [#"^And the refusal message suggests webfetch$"
    (fn [] (assert! (str/includes? (str (:verdict @ctx)) "webfetch")
                    (str "refusal lacks webfetch: " (pr-str (:verdict @ctx))))
             true)]
   [#"^And the refusal message suggests using read_file instead$"
    (fn [] (assert! (str/includes? (str (:verdict @ctx)) "read_file")
                    (str "refusal lacks read_file: " (pr-str (:verdict @ctx))))
             true)]])
