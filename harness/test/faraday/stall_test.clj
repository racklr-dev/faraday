;; faraday-harness stall guard: a model that keeps making valid-but-useless
;; (read-only) tool calls must stop early with a clear error, not grind to
;; :max-turns. Hermetic (fake call/exec seams).
(ns faraday.stall-test
  (:require [faraday.harness.app :as app]
            [faraday.harness.turn :as turn]
            [glimmer.ratom :as r]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(let [state (r/atom {:messages []})
      calls (atom 0)
      call (fn [msgs]
             (if (some #(str/includes? (str (:content %)) "do not call tools") msgs)
               "{:done \"here is the answer\"}"
               (do (swap! calls inc)
                   (if (= 1 @calls)
                     "{:tool-call {:name \"edit_file\" :args {:path \"a\"}}}"
                     "{:tool-call {:name \"board\" :args {}}}"))))
      exec (fn [name _]
             (if (= name "edit_file")
               {:status :ok :exit 0 :stdout "" :progress? true}
               {:status :ok :exit 0 :stdout "" :progress? false}))
      opts {:call call :exec exec :system "S" :max-turns 8 :max-stall 3}]
  (turn/run-turn! opts state [{:role :user :content "x"}])
  (check "stall ends with a final answer" "here is the answer" (-> @state :messages last :content))
  (check "stall clears the error banner" nil (:error @state))
  (check "after progress, useless reads stop early (not 8 tool calls)"
         true (> 8 (count (filter #(= :tool-call (:role %)) (:messages @state))))))

(let [b (atom {:failures 0 :open? false})
      f (#'app/with-circuit-breaker b (fn [_] ""))]
  (f nil) (f nil)
  (let [r (f nil)]
    (check "circuit opens after 3 give-ups" true (str/includes? (str (:done r)) "circuit open")))
  (let [r (f nil)]
    (check "open circuit short-circuits" true (str/includes? (str (:done r)) "circuit open"))))

(let [b (atom {:failures 0 :open? false})
      f (#'app/with-circuit-breaker b (fn [x] (if (= x :good) "ok" "")))]
  (f nil) (f nil) (f :good)
  (check "a good answer resets the breaker" false (:open? @b)))

(let [calls (atom 0)
      state (r/atom {:messages [{:role :user :content "x"}] :busy? true})
      interrupt (atom true)
      opts {:call (fn [_] (swap! calls inc) "{:done \"never\"}")
            :exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
            :system "S" :max-turns 4 :interrupt interrupt}]
  (turn/run-turn! opts state [{:role :user :content "x"}])
  (check "interrupt stops before any model call" 0 @calls)
  (check "interrupt appends a Stopped note" "Stopped." (-> @state :messages last :content))
  (check "interrupt clears busy" false (:busy? @state)))

(let [calls (atom 0)
      state (r/atom {:messages []})
      opts {:call (fn [_] (swap! calls inc) "{:tool-call {:name \"run_shell\" :args {:argv [\"sleep\" \"99\"]}}}")
            :exec (fn [_ _] {:status :error :error "interrupted" :interrupted? true})
            :system "S" :max-turns 4}]
  (turn/run-turn! opts state [{:role :user :content "x"}])
  (check "interrupted tool stops the turn" "Stopped." (-> @state :messages last :content))
  (check "interrupted tool makes one model call" 1 @calls)
  (check "interrupted tool clears busy" false (:busy? @state)))

;; esc mid-model-call: the interrupt atom flips while the model is thinking, so
;; the partial (blank) reply must not be acted on or reported — the turn stops
;; immediately with a Stopped note.
(let [calls (atom 0)
      state (r/atom {:messages []})
      interrupt (atom false)
      opts {:call (fn [_]
                    (swap! calls inc)
                    (reset! interrupt true)   ; esc lands while the model streams
                    "")
            :exec (fn [_ _] {:status :ok :exit 0 :stdout "x"})
            :system "S" :max-turns 4 :interrupt interrupt}]
  (turn/run-turn! opts state [{:role :user :content "x"}])
  (check "interrupt during a model call stops immediately" "Stopped." (-> @state :messages last :content))
  (check "interrupt during a model call makes one model call" 1 @calls)
  (check "interrupt during a model call clears busy" false (:busy? @state)))

(println "ALL STALL TESTS PASSED")
(shutdown-agents)
