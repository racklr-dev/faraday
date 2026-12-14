;; faraday.harness.cli — the single source of truth for the faraday CLI's
;; commands. The --help text is GENERATED from `commands` (never hand-written),
;; so a command added to the dispatch is documented automatically; a
;; triangulated test asserts the help and the data stay in sync. Pure, so writ
;; can check the generation.
(ns faraday.harness.cli
  (:require [clojure.string :as str]))

(def commands
  [{:name "init" :summary "create .faraday/harness.db and register the project"}
   {:name "project" :summary "show (or add) the project for the current directory"}
   {:name "scope" :summary "add/list/set-meta a source scope"}
   {:name "hook" :summary "add/list/enable/disable/remove a hook"}
   {:name "task" :summary "add/list/show/start/close a task"}
   {:name "hooks-for" :summary "reify a scope's nested hooks as loop-as-data"}
   {:name "run" :summary "fire a task's hooks around a yieldable scheduler loop"}
   {:name "improve" :summary "propose a manifest rewrite, gate it, persist the winner"}
   {:name "board" :summary "kanban by status"}
   {:name "chat" :summary "a chat TUI over the DeepSeek completions API"}
   {:name "agent" :summary "run a headless agent turn over a work order or board task (no TUI)"}
   {:name "config" :summary "print or validate the resolved settings.json surface"}
   {:name "models" :summary "list models: the models.dev catalog, a provider's models, or a local server's /models"}
   {:name "world" :summary "jolt.image migration: scan/dump/restore/stubs"}
   {:name "serve" :summary "web dashboard -> http://127.0.0.1:8787 (manage it with `faraday gateway`)"}
   {:name "gateway" :summary "manage the web gateway as a user service (on/off/restart/status)"}])

(defn command-names
  "The ordered command names. Total: a non-map command, or one without a
  string :name, is skipped rather than contributing a nil."
  [cmds]
  (into [] (keep (fn [c] (when (and (map? c) (string? (:name c))) (:name c)))
                 (if (sequential? cmds) cmds []))))

(defn help-text
  "Generate the --help text from `commands`: one 'name — summary' line per
  command, so the doc can never drift from the command list."
  [cmds]
  (str "faraday — the harness CLI\n\n"
       "usage: bin/faraday <command> [args]\n\n"
       "commands:\n"
       (str/join "\n" (map (fn [{:keys [name summary]}]
                             (str "  " name " — " summary))
                           cmds))
       "\n"))
