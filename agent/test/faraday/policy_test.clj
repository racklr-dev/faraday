;; faraday.policy seam (ext/eBPF model, P1): the default reproduces today's
;; hardcoded compaction behavior; resolve-policy lets an override change it.
(ns faraday.policy-test
  (:require [faraday.policy :as policy]
            [faraday.agent.mw :as mw]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(let [p (policy/default-policy)
      sc (:compaction/should-compact p)
      ca (:compaction/compact-action p)]
  (check "default trigger is 0.75" 0.75 (:compaction/trigger p))
  (check "default prune-bytes is 500" 500 (:compaction/prune-bytes p))
  (check "default should-compact folds past trigger*window" true
         (sc {:tokens 80 :window 100 :n 10} 0.75))
  (check "default should-compact does not fold below trigger" false
         (sc {:tokens 70 :window 100 :n 10} 0.75))
  (check "default should-compact needs a middle (n > 2)" false
         (sc {:tokens 90 :window 100 :n 2} 0.75))
  (check "default should-compact is inert without a window" false
         (sc {:tokens 999 :window nil :n 10} 0.75))
  (check "default compact-action prunes a long tool result" :prune
         (ca {:role :tool-result :text-len 600} 500))
  (check "default compact-action keeps a short tool result" :keep
         (ca {:role :tool-result :text-len 100} 500))
  (check "default compact-action keeps non-tool entries" :keep
         (ca {:role :assistant :text-len 10000} 500)))

;; -- output hook (truncate-tool-out's decision) ------------------------------
(let [p (policy/default-policy)
      st (:output/should-truncate p)]
  (check "default output max-lines is 80" 80 (:output/max-lines p))
  (check "default output max-chars is 10000" 10000 (:output/max-chars p))
  (check "default should-truncate on many lines" true
         (st {:line-count 100 :char-count 100} 80 10000))
  (check "default should-truncate on many chars" true
         (st {:line-count 5 :char-count 20000} 80 10000))
  (check "default should-truncate keeps short output" false
         (st {:line-count 5 :char-count 100} 80 10000)))

;; resolve-policy merges an override over the default; a nil removes a key
(let [never (fn [_ _] false)
      p (policy/resolve-policy {:compaction/should-compact never
                                :compaction/trigger nil})]
  (check "override replaces should-compact" never (:compaction/should-compact p))
  (check "a nil value removes a key" nil (:compaction/trigger p))
  (check "unmentioned keys keep the default" 500 (:compaction/prune-bytes p)))

;; the seam through wrap-compress: a never-fold policy leaves the transcript alone
(let [f ((mw/wrap-compress {:context-window 100 :trigger 0.75
                            :policy {:compaction/should-compact (fn [_ _] false)}})
         identity)
      out (:transcript (f {:transcript [{:role :user :content "task"}
                                        {:role :assistant :content (apply str (repeat 400 "x"))}
                                        {:role :user :content "tail"}]}))]
  (check "a never-fold policy skips compaction (3 entries, no :compressed)" 3 (count out)))

;; -- the loop-free DSL + static checker (P2) --------------------------------
(let [sc-form [:and [:> [:get :window] 0] [:> [:get :n] 2]
               [:> [:get :tokens] [:* [:get :trigger] [:get :window]]]]]
  (check "check-form accepts a valid hook form" nil
         (policy/check-form sc-form #{:tokens :window :n :trigger}))
  (check "check-form rejects an unknown op" true
         (str/includes? (policy/check-form [:frobnicate 1] #{}) "unknown op"))
  (check "check-form rejects an unknown state key" true
         (str/includes? (policy/check-form [:get :nonsense] #{:tokens}) "unknown state key"))
  (check "check-form rejects a disallowed (list) form" true
         (str/includes? (policy/check-form (list :+ 1 2) #{}) "disallowed form"))
  (check "check-form rejects a raw symbol (mutation/I/O is not expressible)" true
         (str/includes? (policy/check-form 'swap! #{}) "disallowed form"))
  (check "a bare keyword is a literal (return value), not a state read" nil
         (policy/check-form :keep #{:role :text-len}))

  (let [f (policy/compile-hook :compaction/should-compact sc-form)]
    (check "a compiled hook folds past trigger*window" true
           (f {:tokens 80 :window 100 :n 10} 0.75))
    (check "a compiled hook does not fold below trigger" false
           (f {:tokens 70 :window 100 :n 10} 0.75))
    (check "a compiled hook needs a middle (n > 2)" false
           (f {:tokens 90 :window 100 :n 2} 0.75))))

(let [sc-form [:and [:> [:get :window] 0] [:> [:get :n] 2]
               [:> [:get :tokens] [:* [:get :trigger] [:get :window]]]]
      bad-form [:if [:> [:get :window] 0] :keep] ; arity 2, :if needs 3
      _ (check "compile-hook throws on a rejected form" true
               (try (policy/compile-hook :compaction/should-compact bad-form) false
                    (catch Exception _ true)))
      valid {:compaction/should-compact sc-form}
      _ (check "check-policy is nil on a valid policy" nil (policy/check-policy valid))
      invalid {:compaction/should-compact bad-form}
      _ (check "check-policy reports the first rejected hook" true
               (and (= :compaction/should-compact (:hook (policy/check-policy invalid)))
                    (string? (:error (policy/check-policy invalid)))))
      realized (policy/realize-policy valid)]
  (check "realize-policy compiles EDN hooks into fns" true
         (and (ifn? (:compaction/should-compact realized))
              ((:compaction/should-compact realized) {:tokens 80 :window 100 :n 10} 0.75))))

;; -- the verifier (P3): bounded enumeration + default rules ------------------
(let [good [:and [:number? [:get :window]] [:> [:get :window] 0] [:> [:get :n] 2]
            [:>= [:get :tokens] [:* [:get :trigger] [:get :window]]]]]
  (check "verify-hook passes a policy that satisfies every rule" nil
         (policy/verify-hook :compaction/should-compact good
                             (filter #(= :compaction/should-compact (:hook %)) policy/default-rules)))
  (check "verify-policy passes a good policy" nil
         (policy/verify-policy {:compaction/should-compact good}))
  (let [v (policy/verify-hook :compaction/should-compact false
                              (filter #(= :compaction/should-compact (:hook %)) policy/default-rules))]
    (check "a never-compact policy is rejected at the overflow rule" :compact-before-overflow (:rule v))
    (check "the counterexample names the concrete state + decision" true
           (and (map? (:env v)) (contains? (:env v) :tokens) (false? (:decision v)))))
  (let [v (policy/verify-hook :compaction/should-compact true
                              (filter #(= :compaction/should-compact (:hook %)) policy/default-rules))]
    (check "an always-compact policy is rejected at the thrash rule" :no-premature-compact (:rule v)))
  (let [v (policy/verify-hook :compaction/compact-action :prune
                              (filter #(= :compaction/compact-action (:hook %)) policy/default-rules))]
    (check "a prune-everything action is rejected at the evidence rule" :never-prune-non-tool (:rule v))
    (check "the evidence counterexample is a non-tool role" true
         (not= :tool-result (:role (:env v))))))

;; -- safe fallback (P4): load-policy or revert to the default ----------------
(let [good {:compaction/should-compact
            [:and [:number? [:get :window]] [:> [:get :window] 0] [:> [:get :n] 2]
             [:>= [:get :tokens] [:* [:get :trigger] [:get :window]]]]}
      r (policy/load-policy good)]
  (check "load-policy accepts a good policy" true (:ok r))
  (check "load-policy realizes the policy to fns" true (ifn? (get-in r [:policy :compaction/should-compact]))))

(let [r (policy/load-policy {:compaction/should-compact [:frobnicate 1]})]
  (check "load-policy falls back on a static reject" false (:ok r))
  (check "a static reject returns the DEFAULT policy" true
         (ifn? (get-in r [:policy :compaction/should-compact])))
  (check "a static reject carries the rejection" true
         (and (= :compaction/should-compact (:hook (:error r)))
              (string? (:error (:error r))))))

(let [r (policy/load-policy {:compaction/should-compact false})]
  (check "load-policy falls back on a rule violation" false (:ok r))
  (check "a rule violation names the rule" :compact-before-overflow (:rule (:error r)))
  (check "the fallback is the default policy (known-good)" true
         (ifn? (get-in r [:policy :compaction/should-compact]))))

(check "load-policy never throws on garbage" true
       (let [r (try (policy/load-policy {:compaction/should-compact [:get :nope]})
                    (catch Throwable _ nil))]
         (and r (false? (:ok r)) (ifn? (get-in r [:policy :compaction/should-compact])))))

(let [note (policy/violation->note {:rule :never-prune-non-tool
                                    :hook :compaction/compact-action
                                    :env {:role :assistant :text-len 100 :threshold 500}
                                    :decision :prune})]
  (check "violation->note names the rule, hook, and counterexample" true
         (and (str/includes? note "never-prune-non-tool")
              (str/includes? note "compact-action")
              (str/includes? note ":assistant")
              (str/includes? note ":prune"))))

;; -- the three timescales (P5): author-policy repair loop --------------------
(let [p (policy/policy-prompt)]
  (check "policy-prompt names the hooks" true (str/includes? p "should-compact"))
  (check "policy-prompt teaches the :get state read" true (str/includes? p "[:get :key]")))

(let [good {:compaction/should-compact
            [:and [:number? [:get :window]] [:> [:get :window] 0] [:> [:get :n] 2]
             [:>= [:get :tokens] [:* [:get :trigger] [:get :window]]]]}
      feedbacks (atom [])
      propose (fn [feedback]
                (swap! feedbacks conj feedback)
                (if (nil? feedback)
                  {:compaction/should-compact false}   ; bad first proposal
                  good))
      r (policy/author-policy propose)]
  (check "author-policy repairs a bad first proposal" true (:ok r))
  (check "the repair round saw the counterexample" true
         (str/includes? (str (second @feedbacks)) "compact-before-overflow"))
  (check "the accepted policy is fn-valued" true
         (ifn? (get-in r [:policy :compaction/should-compact]))))

(let [r (policy/author-policy (fn [_] {:compaction/should-compact false})
                              :max-attempts 2)]
  (check "author-policy gives up after max attempts" [false 2]
         [(:ok r) (:attempts r)])
  (check "giving up still carries the last rejection" true (string? (:error r))))

(println "ALL POLICY TESTS PASSED")
