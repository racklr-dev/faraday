;; faraday.harness.seal-core — the PURE core of the seal policy and the
;; overseer's judgment, extracted so writ can target it (seal.clj's improve!
;; is multi-arity and self.clj does IO, so neither is a valid writ target).
;; Nothing here touches the host: run-metrics measures a run result,
;; regressed? compares efficiency, judge-chain walks the generation chain.
(ns faraday.harness.seal-core)

(defn run-metrics
  "Measure a run result: {:tool-calls n :tokens t :tokens-per-call r}.
  Tokens come from :usage when the run carries it, else 0. tokens-per-call is
  nil when the run made no tool-calls (nothing to divide)."
  [res]
  (let [calls (count (filter #(= :tool-call (:role %)) (:transcript res)))
        toks (get-in res [:usage :total_tokens] 0)]
    {:tool-calls calls
     :tokens toks
     :tokens-per-call (when (pos? calls) (/ toks calls))}))

(defn regressed?
  "True when m is worse than the baseline: more tokens per tool-call. A nil
  baseline (first seal) never regresses."
  [baseline m]
  (boolean (and baseline
                (:tokens-per-call baseline)
                (:tokens-per-call m)
                (> (:tokens-per-call m) (:tokens-per-call baseline)))))

(defn judge-chain
  "Pure pavlov judgment over the sealed generations: walk them oldest to
  newest; a generation whose tokens-per-call improved on its predecessor is
  rewarded by the delta, a regressed one is quashed by the delta. Rollback
  generations are quashed by 1. Returns {:rewards {n q} :quashes {n q}
  :chain [..]}."
  [gens rollbacks]
  (loop [gs gens prev nil acc {:rewards {} :quashes {} :chain []}]
    (if-let [g (first gs)]
      (let [n (:n g)
            tpc (get-in g [:metrics :tokens-per-call])
            pt (get-in prev [:metrics :tokens-per-call])
            q (when (and tpc pt) (max 0 (- pt tpc)))]
        (recur (next gs) g
               (cond
                 (and pt (pos? (or q 0))) (update acc :rewards assoc n q)
                 (and pt (> tpc pt)) (update acc :quashes assoc n (max 1 (- tpc pt)))
                 :else acc)))
      (assoc acc :quashes (merge (:quashes acc)
                                 (zipmap rollbacks (repeat 1)))))))
