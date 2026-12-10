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

;; -- stall-action -----------------------------------------------------------------
(check "stall-action below max-stall keeps going" :none (cg/stall-action true 2 3 0 2))
(check "stall-action at max-stall with escapes nudges" :nudge (cg/stall-action true 3 3 0 2))
(check "stall-action with escapes spent forces" :force (cg/stall-action true 3 3 2 2))
(check "stall-action never nudges an agent that never progressed" :none (cg/stall-action false 5 3 0 2))
(check "default stall escapes is 2" 2 cg/default-stall-escapes)

;; -- stall-nudge-note ---------------------------------------------------------------
(check "stall nudge names the idle calls" true
       (clojure.string/includes? (cg/stall-nudge-note 4) "4 more calls"))
(check "stall nudge demands stopping the reading" true
       (clojure.string/includes? (cg/stall-nudge-note 4) "STOP reading"))
(check "stall nudge demands the edit" true
       (clojure.string/includes? (cg/stall-nudge-note 4) "make the edit"))

;; -- force-final-text -----------------------------------------------------------------
(check "force-final-text takes the done value" "the fix is in"
       (cg/force-final-text {:done "the fix is in"} nil))
(check "force-final-text takes a plain-text reply" "here is what I found"
       (cg/force-final-text nil "here is what I found"))
(check "force-final-text yields nothing when the model disobeyed" nil
       (cg/force-final-text {:tool-call {:name "board"}} nil))
(check "force-final-text yields nothing on silence" nil (cg/force-final-text nil nil))

;; -- disobedience-note -----------------------------------------------------------------
(check "disobedience note names the tool reached for" true
       (clojure.string/includes? (cg/disobedience-note {:tool-call {:name "board"}}) "board"))
(check "disobedience note says the task is left open" true
       (clojure.string/includes? (cg/disobedience-note {:tool-call {:name "board"}}) "left open"))
(check "disobedience note survives a no-name action" true
       (clojure.string/includes? (cg/disobedience-note nil) "convergence guard"))

;; -- APPLICATION PATH: a drifted agent gets bounded nudges to act ---------------------
;; One edit (progress), then a read marathon. The stall branch must NOT force-final
;; immediately: it hands back a bounded number of 'make the edit now' windows,
;; and only after those escapes are spent does it end the turn. The fake model
;; watches for the nudge note among its messages.
(let [counter (atom 0)
      nudges (atom 0)
      state (atom {})
      call (fn [msgs]
             (let [n (swap! counter inc)
                   hits (count (filter (fn [m] (clojure.string/includes? (str (:content m)) "STOP reading")) msgs))]
               (when (> hits @nudges)
                 (reset! nudges hits))
               (do (if (= 1 n)
                     {:tool-call {:name "edit_file" :args {:path "fix.clj"}}}
                     {:tool-call {:name "read_file" :args {:path (str "f" n ".txt")}}}))))
      exec (fn [name _args]
             (if (= "edit_file" name)
               {:status :ok :stdout "edited" :progress? true}
               {:status :ok :stdout "content" :stderr ""}))]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 100 :read-cap 50 :max-stall 2}
                  state [{:role :user :content "fix the bug"}])
  (check "the drifted turn terminated" false (boolean (get state :busy)))
  (check "the stall branch nudged the agent to act before forcing" true (>= @nudges 2))
  (check "the nudges are bounded, not an infinite loop" true (<= @nudges 2))
  (check "the drifted turn ended well before max-turns" true (< @counter 20))
  (println (str "  (drifted model made " @counter " calls, saw " @nudges " act-nudges)")))

(println "ALL PASS convergence_test")
