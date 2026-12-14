;; faraday.agent-failure-spec — the writ spec for the pure failure-reflection
;; decision (dirge failure_tracker port). States what a consecutive-failure
;; streak is and when it must trigger a reflection nudge.
(ns faraday.agent-failure-spec
  (:require [clojure.string :as str]
            [faraday.agent.failure :as failure]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.agent.failure {:require :tested})

(ann failure-streak [(Vec Any) -> Nat])
(ann should-reflect? [Nat Nat -> Any])
(ann reflection-nudge [Nat -> String])

(refine Entries (Vec Any))
(refine Streak [n Nat] (<= 0 n 1000))

;; the step is the ann above: entries in, streak out. The streak's meaning is
;; the refinement's predicate, not a graph state.

;; three errored results (tool-calls between) -> streak 3
(law three-errors-streak-three
  (= 3 (failure/failure-streak
        [{:role :tool-call :name "run_shell"}
         {:role :tool-result :status :error}
         {:role :tool-call :name "run_shell"}
         {:role :tool-result :status :error}
         {:role :tool-call :name "run_shell"}
         {:role :tool-result :status :error}])))

;; a success resets the streak
(law success-resets-the-streak
  (= 1 (failure/failure-streak
        [{:role :tool-result :status :error}
         {:role :tool-result :status :error}
         {:role :tool-result :status :ok}
         {:role :tool-result :status :error}])))

;; a tool-call between errors neither adds nor resets
(law tool-calls-do-not-reset
  (= 2 (failure/failure-streak
        [{:role :tool-result :status :error}
         {:role :tool-call :name "x"}
         {:role :tool-result :status :error}])))

;; empty transcript -> zero
(law empty-is-zero
  (= 0 (failure/failure-streak [])))

;; reflect at the threshold and its multiples, never between
(law reflect-at-threshold-and-its-multiples
  (and (failure/should-reflect? 3 3)
       (failure/should-reflect? 6 3)
       (not (failure/should-reflect? 2 3))
       (not (failure/should-reflect? 4 3))
       (not (failure/should-reflect? 0 3))))

;; the nudge is exact: it names the count and the recovery instruction
(law reflection-nudge-is-exact
  (= "3 tool calls in a row have failed. Stop retrying the same way: name the shared root cause, then take a DIFFERENT approach (a different tool, a simpler first step, or answer plainly with what is blocking you)."
     (failure/reflection-nudge 3)))

;; the nudge names whatever streak it was handed
(law reflection-nudge-names-the-streak
  (forall [n Nat]
    (str/starts-with? (failure/reflection-nudge n) (str n " tool calls"))))
