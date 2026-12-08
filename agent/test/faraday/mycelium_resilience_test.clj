;; faraday.mycelium-resilience-test — UC4: the per-cell resilience ladder.
;; Proves classify-error maps faraday's error shapes to the resilience
;; vocabulary, step-breaker is the pure retry/breaker transition (reusing
;; model-agent's repair->escalate->circuit-break shape), and with-resilience
;; wraps a flaky cell handler so a retryable error (timeout) retries, a fatal
;; error breaks the circuit, and an open circuit yields a reassignment brief
;; (UC9) instead of spinning the loop.
(ns faraday.mycelium-resilience-test
  (:require [faraday.mycelium :as myc]
            [faraday.mycelium.resilience :as resil]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- classify-error (the pure classifier) -------------------------------------
(check "classify-error: model-agent circuit-open"
       :circuit-open
       (:type (myc/classify-error {:done {:error :circuit-open}})))

(check "classify-error: model-agent step-invalid"
       :step-invalid
       (:type (myc/classify-error {:done {:error :step-invalid}})))

(check "classify-error: scheduler timeout map"
       :timeout
       (:type (myc/classify-error {:timeout true})))

(check "classify-error: a timeout exception is :timeout"
       :timeout
       (:type (myc/classify-error (ex-info "cell timed out" {}))))

(check "classify-error: a non-timeout exception is :fatal"
       :fatal
       (:type (myc/classify-error (ex-info "boom" {}))))

;; -- step-breaker (the pure retry/breaker transition) -------------------------
(check "step-breaker: retryable with budget left -> :retry"
       {:action :retry :breaker {:failures 0 :open? false}}
       (myc/step-breaker {:failures 0 :open? false} :timeout 2 3))

(check "step-breaker: fatal counts toward the threshold -> :escalate"
       {:action :escalate :breaker {:failures 1 :open? false}}
       (myc/step-breaker {:failures 0 :open? false} :fatal 0 3))

(check "step-breaker: at the threshold the circuit opens -> :break"
       {:action :break :breaker {:failures 3 :open? true}}
       (myc/step-breaker {:failures 2 :open? false} :fatal 0 3))

(check "step-breaker: an open circuit stays open -> :circuit-open"
       {:action :circuit-open :breaker {:failures 3 :open? true}}
       (myc/step-breaker {:failures 3 :open? true} :timeout 5 3))

;; -- with-resilience (the wrapper: retry -> break -> reassignment brief) ------

;; a flaky handler that fails twice (timeout) before succeeding
(let [attempts (atom 0)
      handler (fn [_ _]
                (if (< (swap! attempts inc) 3)
                  (throw (ex-info "flaky cell timed out" {}))
                  {:result :ok}))
      wrapped (resil/with-resilience handler {:max-attempts 3 :cell :test/flaky})]
  (check "with-resilience: retries a timeout until it succeeds"
         {:result :ok}
         (wrapped {} {}))
  (check "with-resilience: made 3 attempts (2 retries + success)"
         3 @attempts))

;; a handler that always fails fatally -> circuit opens after threshold
(let [wrapped (resil/with-resilience (fn [_ _] (throw (ex-info "boom" {})))
                                   {:max-attempts 1 :breaker-threshold 2 :cell :test/fatal})]
  (check "with-resilience: first fatal failure escalates (circuit still closed)"
         :fatal
         (:error (wrapped {} {})))
  (check "with-resilience: second fatal failure opens the circuit"
         :circuit-open
         (:error (wrapped {} {})))
  (check "with-resilience: third call is a reassignment brief (no handler spin)"
         :circuit-open
         (:error (wrapped {} {})))
  (check "with-resilience: the brief names the cell"
         :test/fatal
         (get-in (wrapped {} {}) [:brief :cell])))

(println "ALL MYCELIUM RESILIENCE TESTS PASSED")
