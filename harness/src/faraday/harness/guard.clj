;; faraday.harness.guard — declarative tool-call policy, composed like
;; Claude's permission rules / dirge's guardrails: an ordered table of shell
;; command patterns, each {:re :why :kind}. :kind :reject refuses always
;; (destructive/privileged commands are never allowed); :kind :mutating refuses
;; only when no task is claimed (in_progress) in the transcript. First match
;; wins, and the reason goes back to the model as the refusal, so the model
;; learns the rule at the moment it applies.
(ns faraday.harness.guard
  (:require [clojure.string :as str]))

(def ^:private shell-rules
  "Ordered shell command rules. Reject rules come first."
  [{:re #"\bgit\s+add\s+(-A|--all)\b"
    :why "git add -A stages everything — stage explicit paths"
    :kind :reject}
   {:re #"\brm\s+-rf\s+(/|\*|~)"
    :why "rm -rf on a root/glob/home path"
    :kind :reject}
   {:re #"\bdd\b"
    :why "dd writes raw devices"
    :kind :reject}
   {:re #"\bshred\b"
    :why "shred destroys data irrecoverably"
    :kind :reject}
   {:re #"\b(umount|mount)\b"
    :why "mount/umount changes filesystem state"
    :kind :reject}
   {:re #"\bmkfs\b"
    :why "mkfs formats a filesystem"
    :kind :reject}
   {:re #"\b(fdisk|parted|sfdisk)\b"
    :why "partition-table edits"
    :kind :reject}
   {:re #"\b(reboot|shutdown|poweroff)\b"
    :why "host power control"
    :kind :reject}
   {:re #"\bsudo\b"
    :why "privilege escalation"
    :kind :reject}
   {:re #"\bcurl\b[^|]*\|\s*(ba)?sh"
    :why "curl-pipe-to-shell"
    :kind :reject}
   ;; bare network fetch is an unguarded egress primitive: no allow-list,
   ;; timeout, or size cap. webfetch is the sanctioned replacement (it runs in
   ;; the sandbox under the egress allow-list). wget/nc are the same hole.
   {:re #"\b(curl|wget)\b|\bnc\s"
    :why "bare network fetch — use the webfetch tool instead"
    :kind :reject}
   ;; whole-file cat (no pipe, no redirect) is the wrong tool: read_file (with a
   ;; line range) exists precisely for this. A pipe to head/tail/grep is a
   ;; read-only pager and stays allowed.
   {:re #"\bcat\b[^|>]*$"
    :why "whole-file cat — use read_file (with a line range) instead"
    :kind :reject}
   {:re #"\b(chmod|chown)\s+-R\s+/"
    :why "recursive permission/ownership change on a root path"
    :kind :reject}

   ;; mutating — allowed only while a task is claimed (in_progress)
   {:re #"sed\s+(-i|--in-place)\b"
    :why "in-place edit (sed -i)"
    :kind :mutating}
   {:re #"\b(mv|cp|rm|tee|touch|mkdir|rmdir|install|ln)\s"
    :why "file mutation"
    :kind :mutating}
   {:re #"\bgit\s+(add|commit|push|mv|rm)\b"
    :why "git mutation"
    :kind :mutating}
   {:re #"\bperl\s+-pi\b|\bsponge\b"
    :why "in-place file edit"
    :kind :mutating}
   {:re #">>|\s>\s*[^/&][^&\s]*"
    :why "write redirect"
    :kind :mutating}])

(defn- command [argv]
  (str/join " " (map str argv)))

(def ^:private mutating-git-re
  "Repo-mutating git verbs the guard does not itself refuse, but which still
  change workspace files (so a memoized read-only result goes stale after one)."
  #"\bgit\s+(checkout|reset|stash|switch|restore|merge|rebase|cherry-pick|clean|apply)\b")

(defn mutating-shell?
  "True when a shell argv can change files or repo state: either a :mutating
  guard rule or a repo-mutating git verb. The tool loop uses this to know when a
  successful run_shell invalidates memoized read-only results; read-only shell
  commands (ls, grep, git log/status/diff) do not."
  [argv]
  (let [cmd (command argv)]
    (boolean
     (or (re-find mutating-git-re cmd)
         (some (fn [{:keys [re kind]}]
                 (and (= :mutating kind) (re-find re cmd)))
               shell-rules)))))

(def no-claimed-task-hint
  "The remedy the model sees whenever a mutation is refused for want of a
  claimed task: claim a related task, or create one when none exists."
  "Claim a related task with task_set_status <id> in_progress; if no related
  task exists, create one first (task_add {:title ... :scope ... :body ...
  :priority \"normal\"}), then claim it in_progress.")

(defn claimed?
  "True when the transcript shows a task actually moved to in_progress — the
  claim call must have succeeded (:ok result), so a refused claim cannot open
  the mutation gates for later tool calls."
  [entries]
  (boolean
   (some (fn [[call result]]
           (and (= :tool-call (:role call))
                (= "task_set_status" (:name call))
                (= "in_progress" (:status (:args call)))
                (= :tool-result (:role result))
                (= "task_set_status" (:name result))
                (= :ok (:status result))))
         (partition 2 1 entries))))

(defn- task-status-refusal
  "The refusal when a direct task_set_status transition is refused for want of
  a claimed task: echo the refused id and spell the claim-then-transition
  sequence, so the model acts on the specific task instead of giving up."
  [args]
  (if-let [id (not-empty (str (:id args)))]
    (str "No task is claimed. To set " id " to " (str (:status args))
         ", first claim it: " (pr-str {:id id :status "in_progress"})
         ", then " (pr-str {:id id :status (str (:status args))}) ".")
    (str "No task is claimed. " no-claimed-task-hint)))

(defn- shell-refusal
  "The first shell rule argv trips, as a refusal string, or nil."
  [argv claimed?]
  (let [cmd (command argv)]
    (some
     (fn [{:keys [re why kind]}]
       (when (re-find re cmd)
         (case kind
           :reject (str "Blocked: " why ".")
           :mutating (when-not claimed?
                       (str why " — no task claimed. " no-claimed-task-hint))
           nil)))
     shell-rules)))

(def ^:private board-tools
  "Board-management tools, allowed without a claim — claiming a task is how
  work becomes scoped, so the board itself must stay reachable."
  #{"board" "task_list" "task_show" "task_add"})

(def ^:private meta-tools
  "Harness introspection/memory tools that don't do the task's work — allowed
  without a claim."
  #{"list_tools" "cells" "cell_add" "cell_show" "cell_drop" "cell_keep"
    "loop_get" "loop_set" "improvements" "improvement_show" "session_recall"
    "sandbox_status" "snapshot" "restore" "scope_list" "hook_list" "hooks_for"
    "workflow_list" "workflow_show"})

(defn unclaimed-work-refusal
  "The critique when a work tool is called with no claimed task: what to do
  (claim, or create then claim) and why (the board is the durable record of
  what is being done and whether it is done)."
  [name]
  (str "No task is claimed, so " name " is refused. Work is scoped to a task on "
       "the board — claim the task you are doing with task_set_status <id> "
       "in_progress, or, if none matches, create one first (task_add {:title ... "
       ":scope ... :body ... :priority \"normal\"}) and claim it. Why: the board "
       "is the durable record of what is being done and whether it is done, so "
       "an unclaimed change is untracked work."))

(defn verdict
  "The refusal for a tool call (nil = allowed). :entries is the transcript so
  far, used only to test the claimed-task condition."
  [{:keys [name args] :as tc} entries]
  (let [claimed? (claimed? entries)]
    (cond
      ;; board + meta tools are how the agent finds/claims work and remembers
      ;; state — always allowed
      (or (contains? board-tools name) (contains? meta-tools name)) nil

      ;; claiming (task_set_status -> in_progress) is the act that opens work;
      ;; other transitions still need a claim
      (= "task_set_status" name)
      (when (and (not claimed?) (not= "in_progress" (:status args)))
        (task-status-refusal args))

      ;; shell: reject rules fire always; mutating + read-only work need a claim
      (contains? #{"run_shell" "shell" "exec"} name)
      (or (shell-refusal (:argv args) claimed?)
          (when-not claimed? (unclaimed-work-refusal name)))

      ;; every other tool is work (read_file, run_jolt, edit_file, write_file,
      ;; eval_self, ...) — require a claim
      (not claimed?) (unclaimed-work-refusal name)

      :else nil)))
