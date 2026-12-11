(ns faraday.harness.status
  "Pure derivation of the chat's live status line, so the busy indicator says
  what the agent is actually doing instead of a vague 'working'. The render
  state (:messages :thinking :eval) already accumulates tool-call entries via
  stream/fold, so the current phase is readable at render time with no extra
  plumbing: thinking while the model reasons, the live tool's verb + target
  (reading X / editing X / running X) while a tool runs.

  Redirecting the agent is NOT a status concern and is NOT a new command: the
  operator already steers by typing while the agent works (which interrupts the
  turn and stages the message) or presses esc (immediate stop + stage). A
  separate /interrupt would add nothing over those. The same derivation feeds
  the terminal tab title (terminal-title), which tracks the agent in dirge's
  grammar. Kept pure (no host interop) so the labels are testable and
  spec-able."
  {:owner "allen-munsch" :license "EPL-2.0"})

(defn tool-phase
  "The concrete 'what is this tool doing' label for a tool call: a verb plus
  the target when the args carry one. Falls back to the tool name."
  [name args]
  (let [a (or args {})
        path (or (:path a) (:file a))
        argv (:argv a)]
    (case name
      "read_file" (if path (str "reading " path "…") "reading a file…")
      "write_file" (if path (str "writing " path "…") "writing a file…")
      ("edit" "edit_file") (if path (str "editing " path "…") "editing a file…")
      "grep" (if-let [p (:pattern a)] (str "searching for " p "…") "searching…")
      "outline" (if path (str "outlining " path "…") "outlining…")
      ("run_shell" "shell" "exec") (if (seq argv)
                                     (str "running " (first argv) "…")
                                     "running a command…")
      "board" "reading the board…"
      ("task_list" "task_show" "scope_list" "hook_list" "hooks_for"
       "sandbox_status" "cells" "cell_show" "session_recall" "list_tools")
      "reading state…"
      ("task_set_status" "task_add" "board_edit") "updating tasks…"
      (if name (str name "…") "working…"))))

(defn status-phase
  "The busy indicator's label from the render state: 'writing…' while the answer
  streams, 'thinking…' while the model reasons, else the live tool's phase, else
  'working…'. The answer wins when both channels are live, because a running
  answer means the reasoning is over; :thinking outranks the last tool-call
  because reasoning happens between tool calls."
  [state]
  (let [{:keys [messages thinking answer]} state]
    (cond
      (seq (str answer)) "writing…"
      (seq (str thinking)) "thinking…"
      :else
      (let [last-call (last (filter #(= :tool-call (:role %)) messages))]
        (if last-call
          (tool-phase (:name last-call) (:args last-call))
          "working…")))))

(defn terminal-title
  "The terminal tab title for the chat's state, in dirge's grammar: a solid
  bullet while the session is idle ('● faraday') or the answer streams
  ('responding') or the model reasons ('thinking'), a hollow bullet plus the
  live tool's phase while a tool runs (else 'working'), and a cross when the
  operator is needed - an open confirm dialog ('needs input') outranks a
  faulted turn ('ERROR'). The phase text is the status derivation above, so
  the tab says what the spinner says. Pure; the shell emits it only when it
  changes (faraday.harness.terminal/set-tab-title!) and resets it on exit."
  ([state] (terminal-title state nil))
  ([state dialog]
   (let [{:keys [busy? error thinking answer messages]} state]
     (cond
       (= :confirm (:kind dialog)) "✗ faraday: needs input"
       error                       "✗ faraday: ERROR"
       (seq (str answer))          "● faraday: responding"
       (seq (str thinking))        "● faraday: thinking"
       busy?                       (let [last-call (last (filter #(= :tool-call (:role %)) messages))]
                                     (if last-call
                                       (str "◌ faraday: " (tool-phase (:name last-call) (:args last-call)))
                                       "◌ faraday: working"))
       :else                       "● faraday"))))
