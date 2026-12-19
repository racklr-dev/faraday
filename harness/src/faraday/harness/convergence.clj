(ns faraday.harness.convergence
  "Pure convergence guards for the chat tool loop.

  Session da683852 (qwen4-35b-a3b, a ~3B-active MoE) did 64 read-only ops and
  exactly one mutation across ~134 consecutive no-progress calls, ignored 28
  'act on it' dedup notes, called board {} 20 times, and died on the canned
  'I ran out of tool turns'. The lesson: nudges do not converge a weak model —
  the loop's existing stall counter never armed because it is gated on
  progressed? (mutations), so a pure-read marathon slipped through. These
  decisions therefore REFUSE or FORCE rather than advise.

  Kept pure (no host interop, multi-arity kept single-purpose) so writ can check
  the laws and the BDD feature can drive them on fixture transcripts. The loop
  owns the streak incrementally (its :stall); these fns own the decisions and
  the streak semantics (trailing-no-progress-streak is the spec of that counter)."
  {:owner "allen-munsch" :license "EPL-2.0"}
  (:require [clojure.string :as str]))

(def default-read-cap
  "Consecutive no-progress tool calls before the loop forces convergence. 30 is
  generous for legitimate exploration (da683852 ran ~134) but stops a marathon
  long before the budget dies."
  30)

(def default-dedup-cap
  "Cached repeats of one identical tool call before the 'act on it' replay
  escalates to a refusal — past this the model is clearly ignoring the note."
  3)

(defn converge-decision
  "The loop's enforcement for a no-progress streak: :none until the read-cap,
  then :force (the agent is stuck reading — end the turn rather than let it burn
  the budget). Monotonic in streak: once :force, always :force as the streak
  grows."
  ([streak] (converge-decision streak default-read-cap))
  ([streak read-cap]
   (if (>= streak read-cap) :force :none)))

(defn converge-note
  "The force-final reason handed to the model when the read-cap is hit: name the
  streak and demand convergence (a final answer summarizing findings + next
  step), since a nudge alone was ignored."
  [streak]
  (str "You have made " streak " tool calls in a row without changing anything "
       "(no edit, no state change) — you are stuck reading. Stop. Give your best "
       "final answer now: summarize what you found and the next concrete step, as "
       "exactly one {:done \"...\"} or plain text. Do not call tools."))

(defn dedup-decision
  "A cached-repeat tool call (the exact [name args] already ran this turn):
  :replay (hand back the prior result with the 'act on it' note) for the first
  few repeats, :refuse once the model has ignored it :escalate-cap times.
  Monotonic in repeats."
  ([repeats] (dedup-decision repeats default-dedup-cap))
  ([repeats escalate-cap]
   (if (>= repeats escalate-cap) :refuse :replay)))

(defn dedup-note
  "The structured refusal handed back when a cached repeat has escalated past
  the dedup cap."
  [repeats name]
  (str "you have re-issued this exact " name " call " repeats " times this turn "
       "and ignored the 'act on it' note. Stop re-reading — edit a file or give "
       "your final answer now."))

(def default-error-refusal-cap
  "Consecutive errored calls to one tool before the loop refuses further calls
  to it, so a weak model that keeps re-issuing a failing call is stopped rather
  than nudged. The reflection nudge (faraday.agent.failure) is advisory and a
  weak model ignores it; this refuses. Monotonic: once refused, the refusal is
  a no-progress call that climbs the read-cap to convergence." 3)

(defn error-refusal-decision
  "Whether a fresh call to a tool should be refused for want of an error cap:
  :allow while the tool's consecutive-error count is under the cap, :refuse at
  or past it. Pure — the loop owns the count."
  ([count] (error-refusal-decision count default-error-refusal-cap))
  ([count cap]
   (if (>= (or count 0) cap) :refuse :allow)))

(defn error-refusal-note
  "The refusal handed back when a tool has errored `count` times this turn: name
  the tool and the count, demand a different approach or the answer. Pure."
  [name count]
  (str "this is the " count "th errored call to " name " this turn — stop "
       "re-running it. Change the approach (fix the code/args, use a different "
       "tool) or give your final answer with what is blocking you."))

;; -- early act-now nudge for a pure-read agent ---------------------------------
;; The stall branch only bites AFTER the turn progressed, so an agent that never
;; mutates slipped all the way to the read-cap force (30). This nudges much
;; earlier (8) and reminds it to batch independent reads — the two failures the
;; 2026-12-19 transcript showed: serial single reads and late edit pressure.
(def default-read-nudge
  "Consecutive no-progress tool calls before a not-yet-progressed agent is told
  to act. Well under the read-cap force (30): a nudge at 8 gives a weak model a
  chance to convert reading into editing before the turn is forced to converge."
  8)

(def default-read-nudge-escapes
  "How many 'act now' windows a pure-read agent gets before the read-cap force
  takes over. Bounded so the nudge cannot loop."
  2)

(defn read-nudge-decision
  "What the loop does on a no-progress streak for an agent that has NOT yet
  progressed: :none until read-nudge, :nudge while escapes remain, :spent after
  (the read-cap force at read-cap then ends the turn). Mirrors stall-action."
  ([streak] (read-nudge-decision streak default-read-nudge default-read-nudge-escapes))
  ([streak nudge-cap escape-limit]
   (read-nudge-decision streak nudge-cap 0 escape-limit))
  ([streak nudge-cap nudges escape-limit]
   (cond
     (< streak nudge-cap) :none
     (< nudges escape-limit) :nudge
     :else :spent)))

(defn read-nudge-note
  "The user-turn message the early-nudge branch injects: name the no-progress
  streak, demand the edit if known, and remind the agent to batch independent
  reads instead of one-per-turn. Pure."
  [streak]
  (str "You have made " streak " tool calls in a row without changing anything. "
       "If you already know the edit, make it now. If your next steps are "
       "independent reads, emit them all in ONE reply as a batch — never one "
       "per turn. Do not read another single file next."))

;; -- fuzzy re-read dedup --------------------------------------------------------
;; Exact dedup keys on [name args]; a whole-file read of a path already read
;; this turn is waste even when the args differ trivially. Range reads (:start
;; :end), greps and shells are NOT fuzzy-deduped: a new range or pattern is new
;; information.
(defn fuzzy-read-key
  "The near-duplicate dedup key for a whole-file read: [name path] for
  read_file/outline with a :path and no :start/:end range; nil otherwise."
  [name args]
  (when (and (contains? #{"read_file" "outline"} name)
             (string? (:path args))
             (nil? (:start args))
             (nil? (:end args)))
    [name (:path args)]))

(defn trailing-no-progress-streak
  "Count the trailing consecutive entries for which (progress-fn e) is false —
  the read-marathon signal, independent of whether the agent ever progressed.
  This is the spec of the loop's incremental :stall counter; the loop tracks it
  O(1) per step, this recomputes it for tests/fixtures. progress-fn marks the
  entries that counted as progress (a successful mutation)."
  [entries progress-fn]
  (loop [es (seq (reverse (vec entries))) n 0]
    (if (and (seq es) (not (progress-fn (first es))))
      (recur (rest es) (inc n))
      n)))

(def default-stall-escapes
  "How many 'make the edit now' nudges the stall branch gives a drifted agent
  before it force-finals. Each nudge hands the agent back a fresh max-stall
  window to ACT (edit/verify) instead of ending the turn immediately — a weak
  model that was about to give up gets a chance to finish. Bounded so it cannot
  loop forever."
  2)

(defn stall-action
  "What the loop does when an agent that already progressed drifts back into
  reading (stall >= max-stall). :none until it drifts; :nudge to hand it a
  'make the edit now' turn (allowing it to ACT) while it has escapes left; :force
  (end the turn) once the escapes are spent. Pure — the loop owns the counters."
  ([progressed? streak] (stall-action progressed? streak 3 0 default-stall-escapes))
  ([progressed? streak max-stall nudges escape-limit]
   (cond
     (not progressed?) :none
     (< streak max-stall) :none
     (< nudges escape-limit) :nudge
     :else :force)))

(defn stall-nudge-note
  "The user-turn message the stall branch injects to hand a drifted agent a
  chance to ACT: it made progress, then drifted into reading — stop and make the
  edit/verification now, or state the blocker. Pure."
  [streak]
  (str "You made progress, then " streak " more calls changed nothing — you are "
       "re-reading instead of acting. STOP reading. In your very next tool call, "
       "make the edit or run the verification you have been preparing. If you "
       "truly cannot proceed, say plainly what is blocking you — do not read "
       "another file."))

(defn force-final-text
  "The text to emit for a force-final, or nil when the model gave no usable
  answer: its :done value, or its plain-text reply. nil also when it DISOBEYED
  (tried to call tools instead of answering) — the caller then retries once and
  falls back to disobedience-note. Pure over the parsed action + raw reply."
  [action resp]
  (cond
    (and action (:done action)) (let [d (:done action)]
                                  ;; unwrap a structured :done to its text,
                                  ;; never pr-str it (that flattens the
                                  ;; markdown into one unstyled line)
                                  (cond
                                    (string? d) d
                                    (map? d) (or (some (fn [k] (when (string? (get d k)) (get d k)))
                                                       [:done :text :answer :content])
                                                 (pr-str d))
                                    (vector? d) (str/join "\n" (keep string? d))
                                    :else (pr-str d)))
    (or (:tool-call action) (:tool-calls action)) nil
    (and (string? resp) (seq (str/trim resp))) (str/trim resp)
    :else nil))

(defn disobedience-note
  "The honest fallback when the model refused to give a final answer even after
  the retry — it kept trying to call tools (or went silent) at the convergence
  guard. Names the tool it kept reaching for so the operator sees the intent,
  instead of the canned 'ran out of tool turns'. Pure."
  [action]
  (let [name (or (get-in action [:tool-call :name])
                 (get-in action [:tool-calls 0 :name]))]
    (str "Stopped at the convergence guard - the agent did not give its final "
         "answer" (when name (str " (it kept reaching for " name ")"))
         ". It did not complete the task; what it found is in the transcript "
         "above, and the task is left open.")))

(def default-rescue-turns
  "The tool budget of the rescue loop a stopped guard kicks off. Small on
  purpose: the rescue exists to land ONE concrete corrective action or the final
  answer, not to re-run the whole exploration."
  6)

(defn rescue-decision
  "How a stopped loop should retry: :stop when a rescue already ran once (the
  depth guard - force-final is then the honest last resort), :escalate when the
  setup configured a deeper thinker (:rescue-call seam present), :guide when
  the same model gets the corrective brief instead. Pure."
  [rescue-depth has-rescue-call?]
  (cond
    (>= (or rescue-depth 0) 1) :stop
    has-rescue-call? :escalate
    :else :guide))

(defn corrective-brief
  "The rescue loop's opening instruction: name what the failed loop caught (the
  guard and its diagnosis) and the ONE corrective action to take now. Each brief
  forbids re-exploration and demands either the concrete act or a plain statement
  of the blocker. Pure over (guard diagnosis)."
  [guard diagnosis]
  (case guard
    :read-marathon
    (str "Stop. You spent " diagnosis " calls reading without changing anything. "
         "The reading phase is over: act on what you have learned - make the "
         "edit, run the verification, or state plainly what blocks you. Do not "
         "read another file first.")
    :drift-after-progress
    (str "You made progress, then stalled on " diagnosis " unchanged calls. "
         "Finish the work: run the verification or make the last edit. If you "
         "cannot proceed, say plainly what is blocking you.")
    :progress-report-thrash
    (str "You reported progress " diagnosis " times without finishing. Stop "
         "reporting - do the actual work now, or give your final answer.")
    :parse-failure
    (str "Your tool calls keep failing to parse (" diagnosis " attempts). Emit "
         "exactly one valid action map: one tool call, or {:done \"...\"}.")
    :budget-exhausted
    (str "You have used most or all of your tool turns. The work is partially "
         "done: finish it now with as few calls as possible, then give your "
         "final answer.")
    (str "The loop stopped: " diagnosis " Give your best final answer now, or "
         "take one concrete corrective action.")))
