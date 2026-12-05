;; faraday.calculus.prune test: march M2 prune_tool_output.
;; Run: cd calculus && jolt run test/faraday/calculus/prune_test.clj
(ns faraday.calculus.prune-test
  (:require [faraday.calculus.prune :as p]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def long (apply str (repeat 600 "x")))

(check "under the floor, content passes through"
       "short"
       (p/prune-tool-output "run_shell" "short"))

(check "a lower threshold cannot undercut the floor"
       "short"
       (p/prune-tool-output "run_shell" "short" :threshold 3))

(check "bash folds to one line with the command"
       "[bash] `ls -la` → 1 lines"
       (p/prune-tool-output "run_shell" long :argv ["ls" "-la"]))

(check "read folds to chars + lines"
       "[read] 600 chars, 1 lines"
       (p/prune-tool-output "read_file" long))

(check "grep folds to matches (one per line)"
       "[grep] 600 matches"
       (p/prune-tool-output "grep" (apply str (repeat 600 "m\n"))))

(check "find folds to the first line"
       "[find] src/foo.clj"
       (p/prune-tool-output "find" (str "src/foo.clj\n" (apply str (repeat 600 "y")))))

(check "an unknown tool folds to preview + bytes"
       (str "run_foo " (apply str (repeat 80 "x")) "… (600 chars)")
       (p/prune-tool-output "run_foo" long))

(check "a keyword tool name normalizes like its string"
       "[read] 600 chars, 1 lines"
       (p/prune-tool-output :read_file long))

(println "ALL PRUNE TESTS PASSED")
