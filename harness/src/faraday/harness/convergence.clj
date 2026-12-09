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
  {:owner "allen-munsch" :license "EPL-2.0"})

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
