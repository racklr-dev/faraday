;; faraday.mycelium-board-test — UC10: the workflow as a console observable.
;; Proves workflow-state->board (writ-checked in mycelium_spec.clj) projects a
;; workflow manifest + live loop state into the :workflows board row the
;; Workflows tab renders: id/name/status/cell/turns from the state, open
;; per-cell breakers as :open-circuits, the last predicate decision carried
;; through, and totality (a nil manifest/state is a bare row, never a throw).
;; Run: cd agent && jolt run test/faraday/mycelium_board_test.clj
(ns faraday.mycelium-board-test
  (:require [faraday.mycelium :as myc]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; a parked loop in the faraday.agent.yield shape (what start!/step! produce):
;; the manifest carries the name/id, the loop carries the live state.
(let [manifest {:name "grep-then-summarize" :id :wf
                :cells {:grep {:id :grep} :summarize {:id :summarize}}}
      live {:thread-id "thr_w" :status :yielded :pending-name :grep :turns 4
            :breaker {:grep {:failures 1 :open? false}
                      :summarize {:failures 3 :open? true}}
            :last-decision {:cell :grep :verdict :pass :reason "x matches"}}]

  (check "board: projects name/id/status/cell/turns"
         {:workflow-id "thr_w" :name "grep-then-summarize" :status :yielded
          :cell :grep :turns 4}
         (select-keys (myc/workflow-state->board manifest live)
                      [:workflow-id :name :status :cell :turns]))

  ;; an open per-cell breaker surfaces as an open circuit; a closed one does not
  (check "board: open breakers are the open-circuits"
         [:summarize]
         (:open-circuits (myc/workflow-state->board manifest live)))

  ;; the last predicate decision (a route-verdict) is carried through unchanged
  (check "board: the last predicate decision is carried through"
         {:cell :grep :verdict :pass :reason "x matches"}
         (:last-decision (myc/workflow-state->board manifest live)))

  ;; totality: nil/non-map inputs produce a bare row, never a throw
  (check "board: total over nil/non-map inputs"
         {:workflow-id "?" :name "workflow" :status nil :cell nil
          :open-circuits [] :last-decision nil :turns nil}
         (myc/workflow-state->board nil nil)))

(println "ALL MYCELIUM BOARD TESTS PASSED")
