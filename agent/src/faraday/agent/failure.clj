;; faraday.agent.failure — pure failure-reflection decision, a port of dirge's
;; failure_tracker. Counts CONSECUTIVE errored tool results (across turns; a
;; success resets, a non-result neither adds nor resets) and decides when the
;; model must step back and reflect instead of retrying the same way. No IO,
;; no state: the streak is folded from the transcript entries, so writ can
;; check the laws and both loops (harness run-turn! and agent run!) share it.
(ns faraday.agent.failure)

(def failure-threshold
  "Consecutive-failure escalation that trips the reflection nudge. dirge
  fires early (3) and re-arms every further threshold, never per-call."
  3)

(defn- tool-result-verdict
  "The streak contribution of one entry: 1 for an errored tool result, 0 for a
  successful one, and nil for a non-tool-result (neither adds nor resets)."
  [entry]
  (when (= :tool-result (:role entry))
    (if (= :error (:status entry)) 1 0)))

(defn failure-streak
  "The consecutive-failure escalation at the tail of `entries`: an errored tool
  result adds 1, a success resets to 0, anything else passes through. Folded
  from the head so only the trailing errored run survives."
  [entries]
  (reduce (fn [acc e]
            (if-let [v (tool-result-verdict e)]
              (if (zero? v) 0 (+ acc v))
              acc))
          0
          entries))

(defn should-reflect?
  "True when the failure streak has reached a positive multiple of
  `threshold` (fires at 3, re-arms at 6, 9, ...), so the model is nudged once
  per threshold of failures rather than once per errored call."
  [streak threshold]
  (let [streak (if (number? streak) streak 0)
        threshold (if (number? threshold) threshold 0)]
    ;; a zero (or non-numeric) threshold cannot fire: mod by it is undefined.
    (and (pos? streak) (pos? threshold) (zero? (mod streak threshold)))))

(defn reflection-nudge
  "The recovery-checkpoint message (dirge's 'recovery checkpoint'): name the
  shared root cause, try a DIFFERENT approach, then act or answer."
  [streak]
  (str streak " tool calls in a row have failed. Stop retrying the same way: "
       "name the shared root cause, then take a DIFFERENT approach (a different "
       "tool, a simpler first step, or answer plainly with what is blocking you)."))
