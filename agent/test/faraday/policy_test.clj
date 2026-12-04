;; faraday.policy seam (ext/eBPF model, P1): the default reproduces today's
;; hardcoded compaction behavior; resolve-policy lets an override change it.
(ns jolt.test.policy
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
(let [sc-form [:and [:> :window 0] [:> :n 2] [:> :tokens [:* :trigger :window]]]]
  (check "check-form accepts a valid hook form" nil
         (policy/check-form sc-form #{:tokens :window :n :trigger}))
  (check "check-form rejects an unknown op" true
         (str/includes? (policy/check-form [:frobnicate 1] #{}) "unknown op"))
  (check "check-form rejects an unknown state key" true
         (str/includes? (policy/check-form :nonsense #{:tokens}) "unknown key/op"))
  (check "check-form rejects a disallowed (list) form" true
         (str/includes? (policy/check-form (list :+ 1 2) #{}) "disallowed form"))
  (check "check-form rejects a raw symbol (mutation/I/O is not expressible)" true
         (str/includes? (policy/check-form 'swap! #{}) "disallowed form"))

  (let [f (policy/compile-hook :compaction/should-compact sc-form)]
    (check "a compiled hook folds past trigger*window" true
           (f {:tokens 80 :window 100 :n 10} 0.75))
    (check "a compiled hook does not fold below trigger" false
           (f {:tokens 70 :window 100 :n 10} 0.75))
    (check "a compiled hook needs a middle (n > 2)" false
           (f {:tokens 90 :window 100 :n 2} 0.75))))

(let [sc-form [:and [:> :window 0] [:> :n 2] [:> :tokens [:* :trigger :window]]]
      bad-form [:if [:> :window 0] :keep] ; arity 2, :if needs 3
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

(println "ALL POLICY TESTS PASSED")
