;; faraday.mycelium-brief-test — UC9: reassignment briefs.
;; Proves the pure brief assembly (reassignment-brief merges a base brief with
;; a classified error section into one canonical shape) and the failed-cell ->
;; brief -> repair seam: a schema-failing cell classifies :step-invalid and its
;; brief carries the :error section the harness repair step / HITL egress gate
;; consumes; an open circuit (via with-resilience) yields the same canonical
;; {:cell .. :input .. :error {:type ..}} brief, never an ad-hoc variant.
(ns faraday.mycelium-brief-test
  (:require [faraday.mycelium :as myc]
            [faraday.mycelium.resilience :as resil]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- the pure assembly (base-brief + error-section merge) --------------------
(check "reassignment-brief: merges base + error section"
       {:cell :grep :input {:x 1} :error {:type :timeout :reason "timed out"}}
       (myc/reassignment-brief {:cell :grep :input {:x 1}}
                               {:type :timeout :reason "timed out"}))

;; the real repair seam: a schema-failing cell's classified error is the section
(check "failed cell -> brief: step-invalid is the repair payload"
       {:cell :read :input {:path "x"}
        :error {:type :step-invalid :reason "invalid action"}}
       (myc/reassignment-brief {:cell :read :input {:path "x"}}
                               (myc/classify-error {:done {:error :step-invalid}})))

;; -- the failed-cell -> brief -> (HITL) gate flow via with-resilience --------

;; a fatal failure at threshold 1 opens the circuit: the outer :error is the
;; ladder action (:circuit-open), the brief's :error is the UNDERLYING cause
(let [wrapped (resil/with-resilience (fn [_ _] (throw (ex-info "boom" {})))
                                   {:max-attempts 1 :breaker-threshold 1 :cell :test/cell})
      r (wrapped {} {:x 1})]
  (check "with-resilience: the outer error is the ladder action"
         :circuit-open
         (:error r))
  (check "with-resilience: the brief carries the underlying cause"
         :fatal
         (get-in r [:brief :error :type]))
  (check "with-resilience: the brief is the one canonical shape"
         {:cell :test/cell :input {:x 1} :error {:type :fatal :reason "boom"}}
         (:brief r)))

;; a second call on the open circuit: brief names the circuit-open cause
(let [wrapped (resil/with-resilience (fn [_ _] (throw (ex-info "boom" {})))
                                   {:max-attempts 1 :breaker-threshold 1 :cell :test/cell})]
  (wrapped {} {})
  (check "with-resilience: open circuit yields a canonical circuit-open brief"
         {:cell :test/cell :input {:x 2}
          :error {:type :circuit-open :reason "breaker open"}}
         (:brief (wrapped {} {:x 2}))))

(println "ALL MYCELIUM BRIEF TESTS PASSED")
