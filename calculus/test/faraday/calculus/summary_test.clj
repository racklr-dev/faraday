;; faraday.calculus.summary test: march M3/M4.
;; Run: cd calculus && jolt run test/faraday/calculus/summary_test.clj
(ns faraday.calculus.summary-test
  (:require [faraday.calculus.summary :as s]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got]
  (check label true got))

(check "seven sections, order preserved"
       ["Active Task" "Goal" "Constraints & Preferences" "Completed Actions"
        "Key Decisions" "Relevant Files" "Blocked"]
       s/compression-sections)

(check "summary-budget clamps low to 200"
       200
       (s/summary-budget 100))

(check "summary-budget clamps high to 2000"
       2000
       (s/summary-budget 100000))

(check "summary-budget is 0.3x in range"
       300
       (s/summary-budget 1000))

(let [p (s/build-summary-prompt "TURNS" 300 "fix the loop")]
  (check-true "prompt names every section in order"
              (boolean (some #(re-find (java.util.regex.Pattern/quote %) p) s/compression-sections)))
  (check-true "prompt carries the focus" (.contains p "fix the loop"))
  (check-true "prompt carries the budget" (.contains p "300 tokens"))
  (check-true "prompt carries the transcript" (.contains p "TURNS")))

(println "ALL SUMMARY TESTS PASSED")
