(ns faraday.harness.headless
  "Drive faraday's chat agent loop (run-turn!) headlessly — no TUI, no serve —
  with the real model and the real tool exec-router. It is the SAME loop the
  terminal uses (convergence guards and the turn trace included), minus the
  terminal, so a work order can be run as data: eval it over the jolt nREPL
  socket — the lisp-like way to drive a program over a socket — or from the
  `faraday agent` CLI. The system prompt is the shared agentic one
  (faraday.harness.prompt), so a headless run behaves like the TUI.

  The routing, the work-order framing, and the final-answer extraction are pure
  (route-tool / task-prompt / final-answer) so they are spec-able without a
  model; only run-agent! itself needs the live model."
  {:owner "allen-munsch" :license "EPL-2.0"}
  (:require [faraday.harness.config :as config]
            [faraday.harness.exec :as exec]
            [faraday.harness.llm :as llm]
            [faraday.harness.prompt :as prompt]
            [faraday.harness.tools :as tools]
            [faraday.harness.turn :as turn]))

(defn route-tool
  "Which handler a chat tool name routes to — the pure routing decision, not the
  call: :read-file/:write-file/:edit-file/:grep/:outline for the project file
  tools, :shell for run_shell/shell/exec (host exec), :dispatch for everything
  else (board, task_*, scope_*, cells, recall, ...) over the harness DB. Mirrors
  the chat's exec seam so a headless run routes tools exactly like the TUI."
  [name]
  (cond
    (= "read_file" name) :read-file
    (= "write_file" name) :write-file
    (= "edit_file" name) :edit-file
    (= "grep" name) :grep
    (= "outline" name) :outline
    (contains? #{"run_shell" "shell" "exec"} name) :shell
    :else :dispatch))

(defn exec-router
  "Run a chat tool through the handler route-tool names, against the harness DB
  (hd) and project root. Returns the run_shell-shaped result map (:status :exit
  :stdout :stderr :error, plus :progress? from dispatch)."
  [hd root name args]
  (case (route-tool name)
    :read-file (tools/read-file root args)
    :write-file (or (tools/validate-tool-args name args) (tools/write-file root args))
    :edit-file (or (tools/validate-tool-args name args) (tools/edit-file root args))
    :grep (tools/grep root args)
    :outline (tools/outline root args)
    :shell (exec/host-exec name args)
    :dispatch (tools/dispatch hd root nil name args)))

(defn task-prompt
  "The work order for a board task: its id, title and body, framed so the agent
  carries it out end-to-end. Pure — the framing the `faraday agent <task>` CLI
  and any socket client both use."
  [task]
  (str "Work on board task " (:id task) ": " (:title task) ". " (or (:body task) "")))

(defn final-answer
  "The agent's last word: the final assistant message run-turn! folded into the
  render state (terminal-answer! emits it as a completion), falling back to the
  last :done action's value when the state carries none. Pure over the turn's
  output."
  [state actions]
  (or (->> (:messages @state)
           (filter #(= :assistant (:role %)))
           (map :content)
           (remove nil?)
           last)
      (->> actions reverse (some :done))))

(defn run-agent!
  "Drive one headless agent turn over a work order and return
  {:actions [...] :result <final text> :calls n}. Wires the resolved chat model
  cfg + the tool exec-router + run-turn! (the TUI's own loop). opts: :prompt (the
  work order, required), :root (project root, default cwd), :system (default the
  shared agentic prompt), :max-turns (default 16), :cfg (resolved chat cfg
  override). Eval over the jolt nREPL — (run-agent! {:prompt \"...\"}) — or call
  from `faraday agent`."
  [{:keys [prompt root system max-turns cfg rescue-call] :or {max-turns 16}}]
  (let [root (or root (System/getProperty "user.dir"))
        raw (config/load-config {})
        hd (tools/open root)
        cfg (or cfg (-> (config/resolve-chat raw {})
                        (assoc :tools (tools/openai-tools))))
        sys (or system (prompt/system-prompt {:root root}))
        actions (atom [])
        call (fn [msgs]
               (let [a (:action (llm/completion->result cfg msgs))]
                 (swap! actions conj a)
                 a))
        ;; the setup's configured deeper thinker (last rung of the :escalation
        ;; ladder) drives rescue loops when present; nil means the rescue guides
        ;; the same model with the corrective brief.
        rescue-call (or rescue-call
                        (when-let [rung (config/rescue-role raw)]
                          (let [strong (-> (config/resolve-role raw rung {})
                                           (assoc :tools (tools/openai-tools)))]
                            (fn [msgs]
                              (let [a (:action (llm/completion->result strong msgs))]
                                (swap! actions conj a)
                                a)))))
        state (atom {})]
    (turn/run-turn! {:call call
                     :exec (fn [name args] (exec-router hd root name args))
                     :system sys
                     :max-turns max-turns
                     :rescue-call rescue-call}
                    state [{:role :user :content prompt}])
    {:actions @actions
     :result (final-answer state actions)
     :calls (count @actions)}))
