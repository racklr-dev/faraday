;; faraday.harness.gates — the three finalization gates (march M6) reified
;; as reusable predicate hooks: critic, todo, open-issues. Each gate is a
;; pure predicate of the turn ctx (no DB, no model) that returns a verdict map
;; {:verdict :pass|:nudge|:block :reason s}, the exact vocabulary
;; faraday.agent.mw/make-fire! already enforces. The harness runner injects the
;; taskboard counts (:unfinished-count, :blocked-count) the gates read, so a
;; gate that should fail when the backlog is non-empty actually can — the
;; must-be-able-to-fail rule (SCHEMA.md) holds for these default gates too.
;;
;; default-gates is the three gates as hook data (rows the CLI/harness store);
;; seed-default-gates! registers them under a project + scope. critic is
;; advisory by default (no concrete check -> no wasted model call); todo and
;; open-issues are blocking nudges that re-enter the loop until the backlog
;; clears. The critic predicate can return :block on a high-severity finding,
;; so an operator who configures a concrete critic check and raises the gate to
;; blocking gets a hard stop, while the advisory default only records.
(ns faraday.harness.gates
  "Finalization gates (march M6) as pure predicate hooks + default gate data."
  (:require [clojure.string :as str]
            [faraday.harness :as h]))

;; -- taskboard counts (the facts the gates read) -----------------------------

(defn unfinished-count
  "Open + in_progress tasks, excluding current-task-id (the task being run), so
  the todo gate nudges for the remaining backlog rather than the work in hand.
  Pure over the task maps."
  [tasks current-task-id]
  (count (filter #(and (not= current-task-id (:id %))
                       (contains? #{"open" "in_progress"} (:status %)))
                 tasks)))

(defn blocked-count
  "Blocked tasks — the open issues the open-issues gate must see resolved.
  Pure over the task maps."
  [tasks]
  (count (filter #(= "blocked" (:status %)) tasks)))

;; -- the three predicates ----------------------------------------------------

(defn todo-clear?
  "The todo finalization gate (march M6): re-enter while unfinished tasks
  remain. Reads :unfinished-count from the ctx (open+in_progress tasks in the
  project, excluding the task being run; injected by the harness runner). 0 or
  absent -> :pass; n>0 -> :nudge naming the count, so the loop re-enters and
  keeps working the backlog."
  [ctx]
  (let [n (long (or (:unfinished-count ctx) 0))]
    (if (pos? n)
      {:verdict :nudge
       :reason (str n " unfinished task(s) remain — finish them before finalizing")}
      {:verdict :pass})))

(defn open-issues-clear?
  "The open-issues finalization gate (march M6): blocked tasks are open issues.
  Reads :blocked-count from the ctx (blocked tasks in the project, injected by
  the harness runner). 0 or absent -> :pass; n>0 -> :nudge to resolve the
  blocker. The operator's per-scope choice is nudge (default, re-enter) vs
  block (raise the gate to blocking with a stricter predicate); this predicate
  stays a nudge so a blocking gate re-enters instead of hard-stopping."
  [ctx]
  (let [n (long (or (:blocked-count ctx) 0))]
    (if (pos? n)
      {:verdict :nudge
       :reason (str n " blocked task(s) remain — resolve the blocker before finalizing")}
      {:verdict :pass})))

(defn critic-clear?
  "The critic finalization gate (march M6): severity findings over the
  transcript. Reads :critic-findings from the ctx — a seq of {:severity
  :high|:medium|:low :reason s} injected by a concrete critic check. nil (no
  check configured) -> :pass, so an advisory critic costs nothing when no check
  is configured; a blocking critic is the operator's per-scope choice, and it
  vetoes only when a concrete check produced a high-severity finding.
  Medium/low findings -> :nudge (re-enter to address them)."
  [ctx]
  (let [findings (seq (:critic-findings ctx))]
    (cond
      (nil? findings)
      {:verdict :pass}

      (some #(= :high (:severity %)) findings)
      {:verdict :block
       :reason (str "critic high-severity finding: "
                    (:reason (first (filter #(= :high (:severity %)) findings))))}

      :else
      {:verdict :nudge
       :reason (str (count findings) " critic finding(s): "
                    (str/join "; " (keep :reason findings)))})))

;; -- the default gate set (data) + seeding -----------------------------------

(def default-gates
  "The three finalization gates (march M6) as hook data, in the shape
  faraday.harness/hook-add! stores. critic is advisory (no concrete check ->
  no wasted model call); todo and open-issues are blocking nudges that re-enter
  the loop until the backlog clears. An operator raises critic to blocking only
  when a concrete check is configured, per scope."
  [{:cell "finalize" :position "pre" :kind "gate"
    :how {:predicate 'faraday.harness.gates/todo-clear?}
    :why "unfinished tasks must reach zero before a turn finalizes (nudge re-enters)"
    :gate "blocking"
    :priority 10}
   {:cell "finalize" :position "pre" :kind "gate"
    :how {:predicate 'faraday.harness.gates/open-issues-clear?}
    :why "blocked tasks (open issues) must be resolved before a turn finalizes"
    :gate "blocking"
    :priority 20}
   {:cell "finalize" :position "pre" :kind "gate"
    :how {:predicate 'faraday.harness.gates/critic-clear?}
    :why "critic severity findings on the transcript; advisory unless a concrete check is configured"
    :gate "advisory"
    :priority 30}])

(defn seed-default-gates!
  "Register the three finalization gates under a project + scope. Idempotent by
  content (hook-add! hashes the hook shape), so re-running updates in place and
  never duplicates. Returns the registered hook maps."
  [h project-id scope-id]
  (mapv (fn [g] (h/hook-add! h (assoc g :project-id project-id :scope-id scope-id)))
        default-gates))
