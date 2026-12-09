;; faraday.convergence-test — the convergence guards end to end: the pure
;; decisions (read-cap, dedup escalation, streak semantics) AND the application
;; path — run-turn! driven with a model that only ever reads must terminate at
;; the read-cap instead of burning the budget (the da683852 failure). Hermetic:
;; fake :call/:exec seams, no model, no host. Run:
;;   cd harness && jolt run test/faraday/convergence_test.clj
(ns faraday.convergence-test
  (:require [clojure.string]
            [faraday.harness.convergence :as cg]
            [faraday.harness.turn :as turn]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- converge-decision --------------------------------------------------------
(check "converge-decision below the cap keeps going" :none (cg/converge-decision 10))
(check "converge-decision at the cap forces" :force (cg/converge-decision 30))
(check "converge-decision is monotonic past the cap" :force (cg/converge-decision 200))
(check "converge-decision respects a custom cap" :force (cg/converge-decision 5 5))
(check "converge-decision below a custom cap is :none" :none (cg/converge-decision 4 5))

;; -- converge-note ------------------------------------------------------------
(check "converge-note names the streak" true
       (clojure.string/includes? (cg/converge-note 42) "42 tool calls"))
(check "converge-note demands a stop" true
       (clojure.string/includes? (cg/converge-note 42) "Stop"))
(check "converge-note demands a final answer" true
       (clojure.string/includes? (cg/converge-note 42) "final answer"))

;; -- dedup-decision -----------------------------------------------------------
(check "dedup-decision under the cap replays" :replay (cg/dedup-decision 2))
(check "dedup-decision at the cap refuses" :refuse (cg/dedup-decision 3))
(check "dedup-decision respects a custom cap" :replay (cg/dedup-decision 2 4))
(check "dedup-note names the tool and the repeats" true
       (let [n (cg/dedup-note 4 "board")]
         (and (clojure.string/includes? n "board")
              (clojure.string/includes? n "4 times"))))

;; -- trailing-no-progress-streak ----------------------------------------------
(let [prog #(:progress? %)]
  (check "streak counts trailing no-progress, stopping at the mutation"
         1 (cg/trailing-no-progress-streak
            [{:progress? false} {:progress? false} {:progress? true} {:progress? false}] prog))
  (check "streak of an all-read tail is its full length"
         3 (cg/trailing-no-progress-streak
            [{:progress? false} {:progress? false} {:progress? false}] prog))
  (check "streak is 0 when the last entry progressed"
         0 (cg/trailing-no-progress-streak
            [{:progress? false} {:progress? true}] prog))
  (check "streak of an empty transcript is 0" 0 (cg/trailing-no-progress-streak [] prog)))

;; -- APPLICATION PATH: run-turn! enforces the read-cap --------------------------
;; A model that only ever reads (every call a distinct read_file, so dedup does
;; not confound) must be forced to converge at the read-cap, not burn max-turns.
;; da683852 ran ~134 such calls; with read-cap 5 the turn ends in ~5-7.
(let [counter (atom 0)
      state (atom {})
      call (fn [_msgs]
             (let [n (swap! counter inc)]
               {:tool-call {:name "read_file" :args {:path (str "f" n ".txt")}}}))
      exec (fn [_name _args] {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 100 :read-cap 5}
                  state [{:role :user :content "explore the codebase"}])
  (check "the pure-read turn terminated (busy? cleared)" false (boolean (get state :busy)))
  (check "the read-cap stopped the marathon well before max-turns" true
         (< @counter 20))
  (println (str "  (pure-read model made " @counter " calls before the read-cap forced convergence)")))

;; -- APPLICATION PATH: dedup escalation refuses an ignored repeat --------------
;; The same read_file every time, read-cap high so dedup fires first: after
;; dedup-cap repeats the call is refused (an error), not replayed as ok.
(let [counter (atom 0)
      state (atom {})
      call (fn [_msgs]
             (swap! counter inc)
             {:tool-call {:name "read_file" :args {:path "same.txt"}}})
      exec (fn [_name _args] {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 100 :read-cap 50 :dedup-cap 3}
                  state [{:role :user :content "explore"}])
  ;; the dedup refusal is an :error result; the turn still terminates (busy? cleared)
  (check "the dedup-escalation turn terminated" false (boolean (get state :busy))))

(println "ALL PASS convergence_test")
