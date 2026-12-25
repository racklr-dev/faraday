;; faraday.harness.status — the pure busy-indicator / tab-title derivation.
(ns faraday.status-spec
  (:require [faraday.harness.status :as s]))

(ann tool-phase [Any Any -> Any])
(ann status-phase [Any -> Any])
(ann terminal-title [Any -> Any])

(spec faraday.harness.status {:require :tested})

(law tool-phase-read-file-names-path
  (= "reading x.clj…" (s/tool-phase "read_file" {:path "x.clj"})))

(law tool-phase-run-shell-names-first-argv
  (= "running ls…" (s/tool-phase "run_shell" {:argv ["ls" "-la"]})))

(law tool-phase-falls-back-to-name
  (= "frobnicate…" (s/tool-phase "frobnicate" {})))

(law status-phase-answer-wins
  (= "writing…" (s/status-phase {:answer "hi" :thinking "t"})))

(law status-phase-thinking-when-no-answer
  (= "thinking…" (s/status-phase {:thinking "t"})))

(law status-phase-working-when-idle
  (= "working…" (s/status-phase {})))

(law terminal-title-confirm-dialog-outranks
  (= "✗ faraday: needs input" (s/terminal-title {:busy? true} {:kind :confirm})))

(law terminal-title-error
  (= "✗ faraday: ERROR" (s/terminal-title {:error "boom"})))

(law terminal-title-idle-solid-bullet
  (= "● faraday" (s/terminal-title {:busy? false})))
