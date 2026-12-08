;; faraday.mycelium.resilience — UC4's impure half: with-resilience wraps a cell
;; handler with faraday's per-cell resilience ladder, reusing model-agent's
;; repair->escalate->circuit-break shape over a {:failures n :open? b} breaker
;; atom. The pure core (classify-error / retryable-error? / step-breaker) lives
;; in faraday.mycelium (writ-checked); this wrapper is the effectful state
;; machine the deftest + feature exercise (writ rejects atom/swap!/reset!, so
;; the state machine cannot live in the writ namespace).
(ns faraday.mycelium.resilience
  (:require [faraday.mycelium :as myc]
            [faraday.agent.model :as model]))

(defn with-resilience
  "Wrap a cell handler (fn [resources data] -> result, throwing on a flaky
  failure) with faraday's per-cell resilience ladder (UC4): reuse model-agent's
  repair -> escalate -> circuit-break shape over a {:failures n :open? b}
  breaker atom. A retryable error (classify-error -> :timeout/:step-invalid)
  retries up to :max-attempts (the repair rung, default = the repair rung's
  :attempts in model/default-escalation-ladder); each non-retryable (or
  budget-exhausted) failure counts toward :breaker-threshold, at which the
  circuit opens; an open circuit returns a reassignment brief (UC9) instead of
  spinning the loop.

  opts: :max-attempts (default 2), :breaker-threshold (default 3),
  :cell (a name for the brief). Returns (fn [resources data] result-or-brief)."
  [handler opts]
  (let [max-attempts (or (:max-attempts opts)
                         (get-in model/default-escalation-ladder [0 :attempts])
                         2)
        breaker-threshold (or (:breaker-threshold opts) 3)
        cell (or (:cell opts) :cell)
        breaker (atom {:failures 0 :open? false})]
    (fn [resources data]
      (let [open-brief (myc/reassignment-brief {:cell cell :input data}
                                               {:type :circuit-open
                                                :reason "breaker open"})]
        (if (:open? @breaker)
          {:error :circuit-open :brief open-brief}
          (loop [attempt 1]
            (let [outcome (try {:ok (handler resources data)}
                               (catch Throwable e {:err e}))]
              (if (:ok outcome)
                (do (swap! breaker assoc :failures 0)
                    (:ok outcome))
                (let [c (myc/classify-error (:err outcome))
                      step (myc/step-breaker @breaker (:type c)
                                             (- max-attempts attempt)
                                             breaker-threshold)
                      action (:action step)
                      breaker-next (:breaker step)
                      brief (myc/reassignment-brief {:cell cell :input data} c)]
                  (reset! breaker breaker-next)
                  (case action
                    :retry        (recur (inc attempt))
                    :escalate     {:error (:type c) :brief brief}
                    :break        {:error :circuit-open :brief brief}
                    :circuit-open {:error :circuit-open :brief open-brief}))))))))))
