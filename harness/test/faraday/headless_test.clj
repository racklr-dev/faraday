;; faraday.headless-test — the headless agent driver's pure pieces: tool routing,
;; the board-task work-order framing, and the final-answer extraction. Hermetic —
;; no model, no network (run-agent! itself needs the live model; these pin the
;; pure logic around it). Run: cd harness && jolt run test/faraday/headless_test.clj
(ns faraday.headless-test
  (:require [faraday.harness.headless :as headless]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- route-tool: the pure routing decision ------------------------------------
(check "read_file routes to the file reader" :read-file (headless/route-tool "read_file"))
(check "write_file routes to the file writer" :write-file (headless/route-tool "write_file"))
(check "edit_file routes to the file editor" :edit-file (headless/route-tool "edit_file"))
(check "grep routes to the grep tool" :grep (headless/route-tool "grep"))
(check "outline routes to the outline tool" :outline (headless/route-tool "outline"))
(check "run_shell routes to host shell" :shell (headless/route-tool "run_shell"))
(check "shell routes to host shell" :shell (headless/route-tool "shell"))
(check "exec routes to host shell" :shell (headless/route-tool "exec"))
(check "board routes to dispatch" :dispatch (headless/route-tool "board"))
(check "task_set_status routes to dispatch" :dispatch (headless/route-tool "task_set_status"))
(check "an unknown tool routes to dispatch" :dispatch (headless/route-tool "frobnicate"))

;; -- task-prompt: the work-order framing --------------------------------------
(check "task-prompt frames id, title and body"
       "Work on board task faraday-1: Do the thing. The body text."
       (headless/task-prompt {:id "faraday-1" :title "Do the thing" :body "The body text."}))
(check "task-prompt tolerates a missing body"
       "Work on board task faraday-2: Title only. "
       (headless/task-prompt {:id "faraday-2" :title "Title only"}))

;; -- final-answer: the last word, from state or actions -----------------------
(check "final-answer takes the last assistant message from state"
       "the answer"
       (headless/final-answer (atom {:messages [{:role :user :content "q"}
                                                {:role :assistant :content "the answer"}]})
                              []))
(check "final-answer falls back to the last :done action when state is silent"
       "done-text"
       (headless/final-answer (atom {:messages []})
                              [{:tool-call {:name "board"}} {:done "done-text"}]))
(check "final-answer prefers state over the action fallback"
       "from-state"
       (headless/final-answer (atom {:messages [{:role :assistant :content "from-state"}]})
                              [{:done "from-action"}]))

(println "ALL PASS headless_test")
