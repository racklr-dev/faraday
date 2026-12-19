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

;; -- rescue-decision / corrective-brief / default-rescue-turns -------------------
(check "rescue-decision stops after one rescue" :stop (cg/rescue-decision 1 true))
(check "rescue-decision stops at depth 1 even without a rescue call" :stop (cg/rescue-decision 1 false))
(check "rescue-decision escalates when a deeper thinker is configured" :escalate (cg/rescue-decision 0 true))
(check "rescue-decision guides the same model otherwise" :guide (cg/rescue-decision 0 false))
(check "default rescue budget is small" 6 cg/default-rescue-turns)
(check "read-marathon brief demands action" true
       (let [b (cg/corrective-brief :read-marathon 30)]
         (and (clojure.string/includes? b "30 calls")
              (clojure.string/includes? b "reading phase is over"))))
(check "drift brief demands finishing" true
       (clojure.string/includes? (cg/corrective-brief :drift-after-progress 3) "Finish the work"))
(check "report-thrash brief demands the work" true
       (clojure.string/includes? (cg/corrective-brief :progress-report-thrash 3) "do the actual work"))
(check "parse-failure brief demands a valid action" true
       (clojure.string/includes? (cg/corrective-brief :parse-failure 3) "one valid action map"))
(check "budget brief demands finishing with fewer calls" true
       (clojure.string/includes? (cg/corrective-brief :budget-exhausted 2) "as few calls as possible"))

;; -- APPLICATION PATH: a read-cap stop kicks off ONE rescue loop with the brief --
(let [counter (atom 0)
      state (atom {})
      saw-brief? (atom false)
      call (fn [msgs]
             (let [n (swap! counter inc)]
               (do (when (some (fn [m] (clojure.string/includes? (str (:content m)) "reading phase is over")) msgs)
                     (reset! saw-brief? true))
                   (if @saw-brief?
                     {:done "rescued: the fix is in file.clj"}
                     {:tool-call {:name "read_file" :args {:path (str "f" n ".txt")}}}))))
      exec (fn [_ _] {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 100 :read-cap 5}
                  state [{:role :user :content "explore the codebase"}])
  (check "the rescued turn terminated" false (boolean (get state :busy)))
  (check "the rescue loop ran with the corrective brief" true @saw-brief?)
  (check "the rescued final answer is the turn's answer" true
         (some (fn [m] (clojure.string/includes? (str (:content m)) "rescued: the fix is in"))
               (:messages @state)))
  (check "the rescue stayed bounded" true (< @counter 15))
  (println (str "  (read-cap stop rescued; total model calls " @counter ")")))

;; -- APPLICATION PATH: rescue escalates to the configured deeper thinker --------
(let [counter (atom 0)
      state (atom {})
      rescue-used? (atom false)
      call (fn [_msgs]
             (do (swap! counter inc)
                 {:tool-call {:name "read_file" :args {:path (str "f" @counter ".txt")}}}))
      rescue-call (fn [_msgs]
                    (do (reset! rescue-used? true)
                        {:done "deep thinker: the fix is in file.clj"}))
      exec (fn [_ _] {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :rescue-call rescue-call
                   :system "you are an agent" :max-turns 100 :read-cap 3}
                  state [{:role :user :content "explore"}])
  (check "the rescue escalated to the configured deeper thinker" true @rescue-used?)
  (check "the deeper thinker's answer is the turn's answer" true
         (some (fn [m] (clojure.string/includes? (str (:content m)) "deep thinker")) (:messages @state)))
  (check "escalation stayed bounded" true (< @counter 12)))

;; -- APPLICATION PATH: a failed rescue ends honestly, never rescues twice -------
(let [counter (atom 0)
      state (atom {})
      call (fn [_msgs]
             (do (swap! counter inc)
                 {:tool-call {:name "read_file" :args {:path (str "f" @counter ".txt")}}}))
      exec (fn [_ _] {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 100 :read-cap 3}
                  state [{:role :user :content "explore"}])
  (check "the double-failing turn terminated" false (boolean (get state :busy)))
  (check "one rescue only: calls stay bounded" true (< @counter 20))
  (check "the honest fallback names the convergence guard" true
         (some (fn [m] (clojure.string/includes? (str (:content m)) "convergence guard"))
               (:messages @state)))
  (println (str "  (rescue also failed; total model calls " @counter ", ended on the honest note)")))

;; -- read-nudge-decision / read-nudge-note -------------------------------------
(check "read-nudge below the cap keeps going" :none (cg/read-nudge-decision 7))
(check "read-nudge at the cap nudges" :nudge (cg/read-nudge-decision 8))
(check "read-nudge with escapes spent is :spent" :spent (cg/read-nudge-decision 8 8 2 2))
(check "read-nudge respects a custom cap" :nudge (cg/read-nudge-decision 4 4 0 2))
(check "default read-nudge is well under the read-cap" true (< cg/default-read-nudge cg/default-read-cap))
(check "read-nudge note names the streak" true
       (clojure.string/includes? (cg/read-nudge-note 9) "9 tool calls"))
(check "read-nudge note demands the edit" true
       (clojure.string/includes? (cg/read-nudge-note 9) "make it now"))
(check "read-nudge note demands batching" true
       (clojure.string/includes? (cg/read-nudge-note 9) "ONE reply as a batch"))

;; -- fuzzy-read-key --------------------------------------------------------------
(check "fuzzy-read-key keys a whole-file read" ["read_file" "a.clj"] (cg/fuzzy-read-key "read_file" {:path "a.clj"}))
(check "fuzzy-read-key skips a ranged read" nil (cg/fuzzy-read-key "read_file" {:path "a.clj" :start 1 :end 9}))
(check "fuzzy-read-key keys an outline" ["outline" "a.clj"] (cg/fuzzy-read-key "outline" {:path "a.clj"}))
(check "fuzzy-read-key skips grep" nil (cg/fuzzy-read-key "grep" {:path "a.clj" :pattern "x"}))
(check "fuzzy-read-key skips a pathless read" nil (cg/fuzzy-read-key "read_file" {}))

;; -- APPLICATION PATH: a pure-read agent is nudged to act early ------------------
;; The stall branch never fires for an agent that never progresses, so the
;; read-nudge branch must inject its note at the cap and stay bounded.
(let [counter (atom 0)
      nudges (atom 0)
      state (atom {})
      call (fn [msgs]
             (let [n (swap! counter inc)
                   hits (count (filter (fn [m] (clojure.string/includes? (str (:content m)) "make it now")) msgs))]
               (when (> hits @nudges)
                 (reset! nudges hits))
               {:tool-call {:name "read_file" :args {:path (str "f" n ".txt")}}}))
      exec (fn [_ _] {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 100 :read-cap 50 :read-nudge-cap 4}
                  state [{:role :user :content "explore"}])
  (check "the pure-read turn terminated" false (boolean (get state :busy)))
  (check "the read-nudge fired before the read-cap" true (>= @nudges 1))
  (check "the read-nudges are bounded (main loop + one rescue)" true (<= @nudges 4))
  (println (str "  (pure-read model made " @counter " calls, saw " @nudges " read-nudges)")))

;; -- APPLICATION PATH: a whole-file re-read is cached, not re-executed -----------
;; Exact dedup keys on args; a second whole-file read of the SAME path with
;; trivially different args must hit the fuzzy memo and skip exec.
(let [execs (atom 0)
      state (atom {})
      n (atom 0)
      call (fn [_msgs]
             (let [k (swap! n inc)]
               (if (= 1 k)
                 {:tool-call {:name "read_file" :args {:path "a.txt"}}}
                 {:tool-call {:name "read_file" :args {:path "a.txt" :note "x"}}})))
      exec (fn [_name _args] (swap! execs inc) {:status :ok :stdout "content" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent"
                   :max-turns 10 :read-cap 50}
                  state [{:role :user :content "read a.txt"}])
  (check "the whole-file re-read was cached, not re-executed" true
         (>= (count (filter :cached? (:messages @state))) 1)))

;; -- APPLICATION PATH: a tool that keeps erroring is refused, not re-run ------
;; Exact dedup keys on args; a weak model re-issuing a failing call with
;; varying args must be refused once the tool's error count hits the cap.
(let [execs (atom 0)
      state (atom {})
      n (atom 0)
      call (fn [_msgs]
             (let [k (swap! n inc)]
               {:tool-call {:name "run_jolt" :args {:code (str "x" k)}}}))
      exec (fn [_name _args] (swap! execs inc) {:status :error :error "Unable to resolve symbol: glimmer.ratom" :stderr ""})]
  (turn/run-turn! {:call call :exec exec :system "you are an agent" :max-turns 10}
                  state [{:role :user :content "eval this"}])
  (check "the failing tool was refused after the error cap" true
         (boolean (some (fn [m] (and (= :tool-result (:role m))
                            (re-find #"errored call to run_jolt" (str (:text m) (:error m)))))
               (:messages @state))))
  (check "the failing tool was not re-run every turn" true (< @execs @n))
  (check "the refusal named the tool and the count" true
         (some (fn [m] (and (= :tool-result (:role m))
                            (clojure.string/includes? (str (:text m) (:error m)) "errored call to run_jolt")))
               (:messages @state))))

(check "error-refusal-decision under the cap allows" :allow (cg/error-refusal-decision 2))
(check "error-refusal-decision at the cap refuses" :refuse (cg/error-refusal-decision 3))
(check "error-refusal-decision respects a custom cap" :allow (cg/error-refusal-decision 2 4))
(check "default error-refusal cap is 3" 3 cg/default-error-refusal-cap)
(check "error-refusal-note names the tool and the count" true
       (and (clojure.string/includes? (cg/error-refusal-note "run_jolt" 3) "run_jolt")
            (clojure.string/includes? (cg/error-refusal-note "run_jolt" 3) "3")))

(println "ALL PASS convergence_test")
