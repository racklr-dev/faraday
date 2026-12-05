;; faraday-agent middleware spine test: the wrap-* chain compiled from
;; a manifest + deps. Hermetic: no rap/scheduler/KVM — each wrapper is called
;; directly, and compile-step-fn runs against a fake hook runner + recorder.
;; Proves: history windowing, repair honesty, permission denial, the goal judge,
;; per-cell guardrail firing, and a blocking pre-hook veto.
;; Run: cd faraday/agent && jolt run test/faraday/mw_test.clj
(ns faraday.mw-test
  (:require [clojure.string :as str]
            [faraday.agent.mw :as mw]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true got))

(defn script-manifest []
  {:v 1 :loop-id "mw" :name "mw spine"
   :agent {:kind "script" :script [{:done {:result :ok}}]}})

;; -- wrap-history ------------------------------------------------------------
(let [f ((mw/wrap-history {:window 4}) identity)
      ctx {:transcript (vec (range 10))}
      out (:transcript (f ctx))]
  (check "history windows to the budget" 4 (count out))
  (check "window keeps the task (first entry)" 0 (first out))
  (check "window keeps the tail" 9 (peek out)))

;; -- wrap-compress (token-triggered cell, Edit 2) -----------------------------
(let [f ((mw/wrap-compress {}) identity)
      ctx {:transcript [{:role :user :content "task"}
                        {:role :assistant :content (apply str (repeat 5000 "x"))}
                        {:role :user :content "tail"}]}
      out (:transcript (f ctx))]
  (check "no window passes through unchanged" 3 (count out)))

(let [f ((mw/wrap-compress {:context-window 1000000}) identity)
      ctx {:transcript [{:role :user :content "task"}
                        {:role :assistant :content "hi"}
                        {:role :user :content "more"}]}
      out (:transcript (f ctx))]
  (check "below trigger passes through" 3 (count out)))

(let [f ((mw/wrap-compress {:context-window 100 :trigger 0.75}) identity)
      ctx {:transcript [{:role :user :content "task"}
                        {:role :assistant :content (apply str (repeat 400 "x"))}
                        {:role :user :content "tail"}]}
      out (:transcript (f ctx))]
  (check "token trigger folds the middle to 3 entries" 3 (count out))
  (check "compressed entry carries the fold" :compressed (:role (second out)))
  (check "fallback fold is a string with the ref index" true
         (and (string? (get-in (second out) [:content]))
              (str/includes? (get-in (second out) [:content]) "#2")))
  (check "fallback fold keeps the head" "task" (get-in (first out) [:content]))
  (check "fallback fold keeps the tail" "tail" (get-in (peek out) [:content])))

(let [seen (atom nil)
      f ((mw/wrap-compress {:context-window 100 :trigger 0.75
                            :summarize (fn [prompt] (reset! seen prompt) "SUMMARY")})
         identity)
      ctx {:task "the focus task"
           :transcript [{:role :user :content "task"}
                        {:role :assistant :content (apply str (repeat 400 "y"))}
                        {:role :user :content "tail"}]}
      out (:transcript (f ctx))]
  (check "summarizer's summary becomes the fold content" true
         (str/starts-with? (str (get-in (second out) [:content])) "SUMMARY"))
  (check-true "summarizer got the 7-section prompt" (str/includes? @seen "Active Task"))
  (check-true "prompt carries the focus" (str/includes? @seen "the focus task"))
  (check-true "prompt carries the transcript" (str/includes? @seen "assistant: ")))

(let [f ((mw/wrap-compress {:context-window 100 :trigger 0.75
                            :summarize (fn [_prompt] (throw (ex-info "summarizer down" {})))})
         identity)
      ctx {:transcript [{:role :user :content "task"}
                        {:role :assistant :content (apply str (repeat 400 "x"))}
                        {:role :user :content "tail"}]}
      out (:transcript (f ctx))]
  (check "a throwing summarizer folds honestly, not faults" 3 (count out))
  (check "throwing summarizer falls back to a ref-citing string" true
         (str/includes? (str (get-in (second out) [:content])) "#2"))
  (check "fallback keeps the head" "task" (get-in (first out) [:content]))
  (check "fallback keeps the tail" "tail" (get-in (peek out) [:content])))

(let [long-out (apply str (repeat 600 "z"))
      seen (atom nil)
      f ((mw/wrap-compress {:context-window 100 :trigger 0.75
                            :summarize (fn [prompt] (reset! seen prompt) "S")})
         identity)
      ctx {:transcript [{:role :user :content "task"}
                        {:role :tool-call :name "run_shell" :args {:argv ["cat" "big.txt"]}}
                        {:role :tool-result :name "run_shell" :status "ok"
                         :segments [{:type "text" :content long-out}]}
                        {:role :assistant :content "done"}]}
      out (:transcript (f ctx))]
  (check "compress folds the tool transcript to 3 entries" 3 (count out))
  (check-true "long tool output pruned to a one-liner in the prompt"
              (str/includes? @seen "[bash]"))
  (check-true "pruned prompt drops the full output"
              (not (str/includes? @seen long-out))))

(let [f ((mw/wrap-compress {:cfg {:provider "p" :model "m" :context-tokens 100
                                  :context-tokens-operator-p true}
                            :trigger 0.75}) identity)
      ctx {:transcript [{:role :user :content "task"}
                        {:role :assistant :content (apply str (repeat 400 "x"))}
                        {:role :user :content "tail"}]}
      out (:transcript (f ctx))]
  (check "fixed window via cfg triggers the fold" 3 (count out)))

(let [fired (atom 0)
      f ((mw/wrap-compress {:context-window 100 :trigger 0.75
                            :on-compress! (fn [ctx]
                                            (swap! fired inc)
                                            (check "on-compress! sees the thread-id"
                                                   "thr_rot"
                                                   (:thread-id ctx)))})
         identity)
      ctx {:thread-id "thr_rot"
           :transcript [{:role :user :content "task"}
                        {:role :assistant :content (apply str (repeat 400 "x"))}
                        {:role :user :content "tail"}]}
      _ (f ctx)
      _ (f ctx)]
  (check "on-compress! fires once per fold" 2 @fired))

;; -- wrap-memory: salient inline, breadcrumbs out-of-line, index once --------
(let [dir (str (System/getProperty "java.io.tmpdir") "/faraday-mw-mem-" (java.util.UUID/randomUUID))
      ledg (ledger/new-ledger {:path (str dir "/ledger.db")})
      mem (memory/new-memory {:path (str dir "/memory.db")
                              :ledger ledg
                              :memo (memo/new-memo {:path (str dir "/memo")})})
      tid "thr_mw_mem_test"
      _ (memory/note! mem tid :alpha 1)
      _ (memory/note! mem tid :beta 2)
      _ (memory/demote! mem tid :beta)
      _ (ledger/append! ledg {:thread-id tid :msg-id "m1" :kind "system"
                              :payload {:content "the indexed token mwxyz"}})
      f ((mw/wrap-memory {:memory mem}) identity)
      out (f {:thread-id tid :transcript []})]
  (check "memory injects salient facts inline" {:alpha 1} (:salient out))
  (check "memory injects demoted facts as breadcrumbs" {:beta 2} (:breadcrumbs out))
  (check-true "memory indexes the thread for FTS5"
              (boolean (seq (memory/search mem "mwxyz"))))
  (memory/close! mem))

(let [f ((mw/wrap-memory {}) identity)
      out (f {:thread-id "thr_no_mem" :transcript []})]
  (check "no memory handle leaves the context alone" nil (:salient out))
  (check "no memory still calls the handler" [] (:transcript out)))

;; -- wrap-repair -------------------------------------------------------------
(let [f ((mw/wrap-repair {}) (fn [_] {:bogus true}))
      a (f {})]
  (check "repair turns a malformed action into an honest error"
         :step-invalid (get-in a [:done :error])))

(let [f ((mw/wrap-repair {}) (fn [_] {:tool-call {:name "run" :args {:argv ["echo" "hi"]}}}))
      a (f {})]
  (check "repair passes a valid tool-call through" "run" (get-in a [:tool-call :name])))

;; -- wrap-permission ---------------------------------------------------------
(let [f ((mw/wrap-permission {:decide (fn [_ _] {:allow? false :why "nope"})})
         (fn [_] {:tool-call {:name "run" :args {:argv ["x"]}}}))
      a (f {})]
  (check "permission denial stops the step" :denied (get-in a [:done :error]))
  (check "denial carries the why" "nope" (get-in a [:done :why])))

(let [d (mw/rule-decide [{:op :tool-call :name #"^rm" :allow? false :why "no rm"}])]
  (check "op rule denies a matching tool" false
         (:allow? (d {} {:tool-call {:name "rm" :args {:argv ["-rf" "/"]}}})))
  (check "op rule allows a non-matching tool" true
         (:allow? (d {} {:tool-call {:name "ls" :args {:argv ["/tmp"]}}}))))

;; -- wrap-goal (the independent judge at finalization) ------------------------
(let [f ((mw/wrap-goal {:goal-fn (constantly true)}) (fn [_] {:done {:result :ok}}))
      a (f {})]
  (check "goal judge marks the done action met" true (get-in a [:done :goal-met]))
  (check "goal judge says it judged" true (get-in a [:done :goal-judged])))

;; -- wrap-guardrails: per-cell firing + recording -----------------------------
(let [runs (atom [])
      hooks [{:id "h-orient" :cell "orient" :position "pre" :kind "check"
              :gate "blocking" :how {:command ["true"]} :why "orient check"}
             {:id "h-fin" :cell "finalize" :position "post" :kind "gate"
              :gate "blocking" :how {:command ["true"]} :why "finalize gate"}]
      step (mw/compile-step-fn
            (script-manifest)
            {:hooks hooks
             :record! (fn [r] (swap! runs conj r))
             :run-command (fn [_ _] {:exit 0 :out "" :timeout? false})})
      a (step {:thread-id "thr1" :turns 0
               :transcript [{:role :user :content "task"}]})]
  (check "script step returns done through the spine" :ok (get-in a [:done :result]))
  (check "orient pre and finalize post both ran" 2 (count @runs))
  (check "the right cells fired" #{"orient" "finalize"} (set (map :cell @runs)))
  (check "positions recorded" #{"pre" "post"} (set (map :position @runs)))
  (check-true "every verdict passed" (every? #(= :pass (:verdict %)) @runs)))

;; -- wrap-guardrails: a blocking pre hook vetoes the step ---------------------
(let [runs (atom [])
      hooks [{:id "h-step" :cell "step" :position "pre" :kind "gate"
              :gate "blocking" :how {:command ["false"]} :why "block the step"}]
      step (mw/compile-step-fn
            (script-manifest)
            {:hooks hooks
             :record! (fn [r] (swap! runs conj r))
             :run-command (fn [_ _] {:exit 1 :out "" :timeout? false})})
      a (step {:thread-id "thr1" :turns 1
               :transcript [{:role :user :content "task"}
                            {:role :tool-result :status "ok" :segments []}]})]
  (check "blocking pre hook vetoes" :guardrail-blocked (get-in a [:done :error]))
  (check "veto names the offending hook" "h-step" (get-in a [:done :vetoes 0 :id]))
  (check "the failed hook still recorded" 1 (count @runs))
  (check "the failed verdict is fail" :fail (:verdict (first @runs))))

;; -- a goal-met stop still finalizes (finalize hooks fire) --------------------
(let [runs (atom [])
      hooks [{:id "h-fin" :cell "finalize" :position "post" :kind "gate"
              :gate "blocking" :how {:command ["true"]} :why "finalize gate"}]
      step (mw/compile-step-fn
            (script-manifest)
            {:goal-fn (constantly true)
             :hooks hooks
             :record! (fn [r] (swap! runs conj r))
             :run-command (fn [_ _] {:exit 0 :out "" :timeout? false})})
      a (step {:thread-id "thr1" :turns 0
               :transcript [{:role :user :content "task"}]})]
  (check "goal judge stops the loop" :goal-met (get-in a [:done :result]))
  (check "finalize hook fires on a goal-met stop" 1 (count @runs))
  (check "finalize cell recorded" "finalize" (:cell (first @runs))))

;; -- make-fire!: predicate hooks + the gate-lattice verdict vocabulary --------
(let [runs (atom [])
      fire! (mw/make-fire!
             {:hooks [{:id "h-todo" :cell "finalize" :position "pre" :kind "gate"
                       :gate "blocking" :how {:predicate 'todo-clear?} :why "todo gate"}]
              :record! (fn [r] (swap! runs conj r))
              :resolve (fn [sym] (when (= sym 'todo-clear?) (fn [_] true)))})
      out (fire! :finalize :pre {:transcript []})]
  (check "predicate truthy verdict is pass" :pass (get-in out [:runs 0 :run :verdict]))
  (check "predicate pass is recorded" :pass (:verdict (first @runs)))
  (check "predicate pass does not block" false (:blocked? out))
  (check "predicate pass does not nudge" 0 (count (:nudges out))))

(let [runs (atom [])
      fire! (mw/make-fire!
             {:hooks [{:id "h-critic" :cell "finalize" :position "pre" :kind "gate"
                       :gate "blocking" :how {:predicate 'critic-ok?} :why "critic"}]
              :record! (fn [r] (swap! runs conj r))
              :resolve (fn [sym] (when (= sym 'critic-ok?) (fn [_] nil)))})
      out (fire! :finalize :pre {:transcript []})]
  (check "predicate falsy verdict is fail" :fail (get-in out [:runs 0 :run :verdict]))
  (check "blocking predicate fail vetoes" true (:blocked? out))
  (check "veto names the hook" "h-critic" (get-in out [:vetoes 0 :id])))

(let [runs (atom [])
      fire! (mw/make-fire!
             {:hooks [{:id "h-todo" :cell "finalize" :position "pre" :kind "gate"
                       :gate "blocking" :how {:predicate 'todo-clear?} :why "todo gate"}]
              :record! (fn [r] (swap! runs conj r))
              :resolve (fn [sym] (when (= sym 'todo-clear?)
                                    (fn [_] {:verdict :nudge :reason "3 TODOs left"})))})
      out (fire! :finalize :pre {:transcript []})]
  (check "predicate nudge is not a block" false (:blocked? out))
  (check "predicate nudge re-enters" 1 (count (:nudges out)))
  (check "nudge carries the reason" "3 TODOs left" (get-in out [:nudges 0 :reason])))

(let [runs (atom [])
      fire! (mw/make-fire!
             {:hooks [{:id "h-open" :cell "finalize" :position "pre" :kind "gate"
                       :gate "blocking" :how {:predicate 'open-issues?} :why "open issues"}]
              :record! (fn [r] (swap! runs conj r))
              :resolve (fn [sym] (when (= sym 'open-issues?)
                                    (fn [_] {:verdict :block :reason "unresolved blocker"})))})
      out (fire! :finalize :pre {:transcript []})]
  (check "predicate block vetoes" true (:blocked? out))
  (check "block veto carries the verdict" :block (get-in out [:vetoes 0 :verdict])))

(let [runs (atom [])
      fire! (mw/make-fire!
             {:hooks [{:id "h-adv" :cell "finalize" :position "pre" :kind "gate"
                       :gate "advisory" :how {:predicate 'critic-ok?} :why "advisory critic"}]
              :record! (fn [r] (swap! runs conj r))
              :resolve (fn [sym] (when (= sym 'critic-ok?) (fn [_] nil)))})
      out (fire! :finalize :pre {:transcript []})]
  (check "advisory predicate fail is recorded" :fail (:verdict (first @runs)))
  (check "advisory predicate fail does not block" false (:blocked? out)))

(let [runs (atom [])
      fire! (mw/make-fire!
             {:hooks [{:id "h-skip" :cell "finalize" :position "pre" :kind "gate"
                       :gate "blocking" :how {:middleware 'some-mw} :why "not runnable here"}]
              :record! (fn [r] (swap! runs conj r))
              :resolve (fn [_] nil)})
      out (fire! :finalize :pre {:transcript []})]
  (check "non-runnable blocking hook records skip" :skip (:verdict (first @runs)))
  (check "skip never blocks" false (:blocked? out)))

;; -- wrap-guardrails: a blocking finalize nudge re-enters as {:nudge ..} -----
(let [runs (atom [])
      hooks [{:id "h-todo" :cell "finalize" :position "pre" :kind "gate"
              :gate "blocking" :how {:predicate 'todo-clear?} :why "todo gate"}]
      step (mw/compile-step-fn
            (script-manifest)
            {:hooks hooks
             :record! (fn [r] (swap! runs conj r))
             :resolve (fn [sym] (when (= sym 'todo-clear?)
                                   (fn [_] {:verdict :nudge :reason "clean up TODOs"})))})
      a (step {:thread-id "thr1" :turns 1
               :transcript [{:role :user :content "task"}
                            {:role :tool-result :status "ok" :segments []}]})]
  (check "finalize nudge returns a nudge action" "clean up TODOs" (get-in a [:nudge :reason]))
  (check "nudge action is not a done" nil (:done a)))

(let [runs (atom [])
      hooks [{:id "h-adv" :cell "finalize" :position "pre" :kind "gate"
              :gate "advisory" :how {:predicate 'critic-ok?} :why "advisory"}]
      step (mw/compile-step-fn
            (script-manifest)
            {:hooks hooks
             :record! (fn [r] (swap! runs conj r))
             :resolve (fn [sym] (when (= sym 'critic-ok?)
                                   (fn [_] {:verdict :nudge :reason "polish"})))})
      a (step {:thread-id "thr1" :turns 1
               :transcript [{:role :user :content "task"}
                            {:role :tool-result :status "ok" :segments []}]})]
  (check "advisory nudge records but does not re-enter" :ok (get-in a [:done :result])))

;; -- :base-step-fn override (the chat loop's seam into the spine) -----------
(let [seen (atom nil)
      step (mw/compile-step-fn
            (script-manifest)
            {:goal-fn (constantly false)}
            :base-step-fn (fn [ctx]
                            (reset! seen ctx)
                            {:done "custom answer"})
            :stack [mw/wrap-goal])
      a (step {:transcript [{:role :user :text "hi"}]
               :entries [{:role :user :text "hi"}]})]
  (check "base-step-fn is the innermost handler" "hi" (-> @seen :transcript first :text))
  (check "base-step-fn action passes through the spine" "custom answer" (:done a)))

;; -- ref-citing compaction (#N -> session_recall) ---------------------------
(let [f ((mw/wrap-compress {:context-window 100 :trigger 0.75
                            :summarize (fn [_p] "S")}) identity)
      ctx {:transcript [{:role :user :content "head task"}      ; #1 kept
                        {:role :user :content "step alpha"}      ; #2 folded
                        {:role :assistant :content (apply str (repeat 400 "x"))}  ; #3 folded
                        {:role :user :content "step gamma"}      ; #4 folded
                        {:role :user :content "tail tail"}]}     ; #5 kept
      out (:transcript (f ctx))
      c (str (get-in (second out) [:content]))]
  (check "ref index cites the first folded entry as #2" true (str/includes? c "#2 step alpha"))
  (check "ref index cites a middle entry at its 1-based index" true (str/includes? c "#4 step gamma"))
  (check "ref index names the range" true (str/includes? c "#2..#4"))
  (check "ref index names the recall tool" true (str/includes? c "session_recall"))
  (check "fold keeps head and tail" ["head task" "tail tail"]
         [(get-in (first out) [:content]) (get-in (peek out) [:content])]))

(println "ALL MW TESTS PASSED")
