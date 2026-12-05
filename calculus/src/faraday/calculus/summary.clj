;; faraday.calculus.summary — march M3/M4: the structured standing summary.
;; COMPRESSION-SECTIONS is the 7-section schema (order preserved, per
;; faithful_mapping); build-summary-prompt renders it into the auxiliary-LM
;; prompt; summary-budget clamps the summary's token allowance.
(ns faraday.calculus.summary
  (:require [clojure.string :as str]
            [faraday.calculus.delimiter :as delimiter]))

(def compression-sections
  "march summary_sections, order preserved (all_sections ∧ order_preserved)."
  ["Active Task" "Goal" "Constraints & Preferences" "Completed Actions"
   "Key Decisions" "Relevant Files" "Blocked"])

(def ^:private section-hints
  {"Active Task" "the next action to take (not completed work)"
   "Goal" "the user's objective"
   "Constraints & Preferences" "style and decisions to respect"
   "Completed Actions" "numbered: tool → target → outcome"
   "Key Decisions" "decision + the rejected alternatives"
   "Relevant Files" "path → role"
   "Blocked" "the exact error message, or \"none\""})

(defn summary-budget
  "march summary_budget: clamp(0.3 × tokens, 200, 2000)."
  [tokens]
  (long (max 200 (min 2000 (* 0.3 (or tokens 0))))))

(defn build-summary-prompt
  "march build_summary_prompt: (turns budget focus) -> the auxiliary-LM prompt.
  turns is the transcript text; budget is the token cap; focus is the active
  task topic. Returns a string naming the seven sections in order."
  [turns budget focus]
  (let [sections (str/join "\n"
                           (map (fn [title]
                                  (str title ": " (get section-hints title)))
                                compression-sections))]
    (str "Compress the session transcript below into a standing summary with "
         "exactly these sections, in this order, one line each:\n\n"
         sections
         (when focus (str "\n\nFocus: " focus))
         (when budget (str "\nBudget: " budget " tokens"))
         "\n\nAnswer with only the summary, no preamble.\n\n"
         (delimiter/wrap-reference turns))))
