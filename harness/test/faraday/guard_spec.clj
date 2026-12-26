;; faraday.harness.guard — the declarative tool-call policy under writ.
(ns faraday.guard-spec
  (:require [faraday.harness.guard :as g]))

(ann mutating-shell? [Any -> Any])
(ann claimed? [Any -> Any])
(ann verdict [Any Any -> Any])
(ann unclaimed-work-refusal [Any -> Any])

(spec faraday.harness.guard {:require :tested})

(law mutating-shell-flags-in-place-edits
  (true? (g/mutating-shell? ["sed" "-i" "s/a/b/" "f"])))

(law mutating-shell-flags-repo-mutating-git
  (true? (g/mutating-shell? ["git" "checkout" "main"])))

(law mutating-shell-ignores-read-only
  (false? (g/mutating-shell? ["git" "log" "--oneline"])))

(law claimed-requires-ok-in-progress-claim
  (true? (g/claimed? [{:role :tool-call :name "task_set_status" :args {:status "in_progress"}}
                      {:role :tool-result :name "task_set_status" :status :ok}])))

(law claimed-rejects-refused-claim
  (false? (g/claimed? [{:role :tool-call :name "task_set_status" :args {:status "in_progress"}}
                       {:role :tool-result :name "task_set_status" :status :error}])))

(law verdict-allows-board-tools-unclaimed
  (nil? (g/verdict {:name "task_list" :args {}} [])))

(law verdict-rejects-destructive-shell
  (some? (g/verdict {:name "run_shell" :args {:argv ["rm" "-rf" "/"]}} [])))

(law verdict-requires-claim-for-work-tool
  (some? (g/verdict {:name "read_file" :args {:path "x"}} [])))

(law verdict-allows-work-tool-when-claimed
  (nil? (g/verdict {:name "read_file" :args {:path "x"}}
                   [{:role :tool-call :name "task_set_status" :args {:status "in_progress"}}
                    {:role :tool-result :name "task_set_status" :status :ok}])))
