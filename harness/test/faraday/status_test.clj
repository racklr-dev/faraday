;; faraday.status-test — the live status-line derivation: the concrete phase a
;; tool call reads as, and the busy label from the render state (thinking while
;; the model reasons, else the live tool's phase, else working). Pure, hermetic.
;; Run: cd harness && jolt run test/faraday/status_test.clj
(ns faraday.status-test
  (:require [faraday.harness.status :as st]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- tool-phase: the verb + target per tool ----------------------------------
(check "read_file reads its path" "reading harness/turn.clj…"
       (st/tool-phase "read_file" {:path "harness/turn.clj"}))
(check "edit_file edits its path" "editing config.clj…"
       (st/tool-phase "edit_file" {:path "config.clj"}))
(check "write_file writes its path" "writing out.txt…"
       (st/tool-phase "write_file" {:path "out.txt"}))
(check "grep searches its pattern" "searching for needle…"
       (st/tool-phase "grep" {:pattern "needle"}))
(check "outline outlines its path" "outlining turn.clj…"
       (st/tool-phase "outline" {:path "turn.clj"}))
(check "run_shell runs its first argv word" "running ls…"
       (st/tool-phase "run_shell" {:argv ["ls" "-la"]}))
(check "run_shell without argv is generic" "running a command…"
       (st/tool-phase "run_shell" {}))
(check "board reads the board" "reading the board…"
       (st/tool-phase "board" {}))
(check "task_set_status updates tasks" "updating tasks…"
       (st/tool-phase "task_set_status" {:id 1 :status "done"}))
(check "an unknown tool falls back to its name" "frobnicate…"
       (st/tool-phase "frobnicate" {}))
(check "a nil tool name is working" "working…" (st/tool-phase nil {}))

;; -- status-phase: the busy label from render state ---------------------------
(check "a live thinking stream outranks the last tool" "thinking…"
       (st/status-phase {:thinking "reasoning…"
                         :messages [{:role :tool-call :name "read_file" :args {:path "x.clj"}}]}))
(check "with no thinking, the last tool-call is the phase" "reading x.clj…"
       (st/status-phase {:messages [{:role :user :content "go"}
                                    {:role :tool-call :name "read_file" :args {:path "x.clj"}}]}))
(check "the LAST tool-call wins (not an earlier one)" "editing y.clj…"
       (st/status-phase {:messages [{:role :tool-call :name "read_file" :args {:path "x.clj"}}
                                    {:role :tool-result :name "read_file" :status :ok}
                                    {:role :tool-call :name "edit_file" :args {:path "y.clj"}}]}))
(check "no tool calls yet is working" "working…"
       (st/status-phase {:messages [{:role :user :content "go"}]}))
(check "empty state is working" "working…" (st/status-phase {}))

;; -- terminal-title: the tab title, in dirge's grammar -----------------------
(check "idle is a bare solid bullet" "● faraday"
       (st/terminal-title {:busy? false :messages []}))
(check "a finished turn with old tool calls is idle again" "● faraday"
       (st/terminal-title {:busy? false
                           :messages [{:role :tool-call :name "read_file" :args {:path "x.clj"}}]}))
(check "thinking names the phase" "● faraday: thinking"
       (st/terminal-title {:busy? true :thinking "reasoning…"}))
(check "a streaming answer responds" "● faraday: responding"
       (st/terminal-title {:busy? true :answer "Hi" :thinking "reasoning…"}))
(check "a live tool names what it reads" "◌ faraday: reading harness/turn.clj…"
       (st/terminal-title {:busy? true
                           :messages [{:role :tool-call :name "read_file" :args {:path "harness/turn.clj"}}]}))
(check "busy with no tool call is working" "◌ faraday: working"
       (st/terminal-title {:busy? true :messages [{:role :user :content "go"}]}))
(check "a faulted turn is an error" "✗ faraday: ERROR"
       (st/terminal-title {:busy? false :error "boom"}))
(check "an open confirm dialog needs input" "✗ faraday: needs input"
       (st/terminal-title {:busy? true} {:kind :confirm :message "sure?"}))
(check "needs input outranks a fault" "✗ faraday: needs input"
       (st/terminal-title {:busy? false :error "boom"} {:kind :confirm :message "sure?"}))
(check "a non-confirm dialog does not hijack the title" "● faraday: thinking"
       (st/terminal-title {:busy? true :thinking "r"} {:kind :sheet :title "help"}))

(println "ALL PASS status_test")
