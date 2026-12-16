;; faraday.harness.seal — when to world-dump, and how self-improvement recurses.
;;
;; A generation is sealed at a PROVEN boundary, never on a timer: the harness
;; canaries must pass (self/validate-harness!) and the run that followed the
;; candidate change must not regress the measured efficiency of the last sealed
;; generation. Efficiency is tokens per tool-call over the run's transcript —
;; the cheap proxy for "this generation reasons with less waste". The sealed
;; generation's metrics become the next baseline, so improvement is recursive:
;; mutate -> prove -> measure -> seal|rollback -> new baseline -> mutate again.
;;
;; The driver is pure over a step fn: (step) applies one candidate change and
;; returns a run result {:transcript .. :usage ..}; seal.clj decides, self.clj
;; dumps, the bus announces. Nothing here knows how a change is produced —
;; eval_self, a mycelium manifest, or a human edit all feed the same seam.
(ns faraday.harness.seal
  (:require [faraday.harness.self :as self]
            [faraday.harness.seal-core :as sc]
            [faraday.bus :as bus]))

(defn seal-if-better!
  "Prove-and-seal: run the canaries, then seal generation n carrying m as its
  metrics unless m regressed the baseline. Returns {:sealed? :man :reason}."
  [dir note m baseline]
  (self/validate-harness!)
  (if (sc/regressed? baseline m)
    {:sealed? false :reason :regressed :metrics m :baseline baseline}
    (let [man (self/seal-generation! dir note :metrics m)]
      {:sealed? true :man man :reason :sealed :metrics m})))

(defn improve!
  "Recursive self-improvement over a step fn. Each round: (step) applies one
  candidate change and returns a run result; seal-if-better! seals it when it
  does not regress the last sealed generation's efficiency, else the round
  stops (the caller rolls back or mutates differently). Returns the trace
  [{:round :sealed? :reason :metrics ..} ..] and stops at :regressed or
  :max-depth. max-depth defaults to 8."
  [dir step & {:keys [max-depth note] :or {max-depth 8 note "self-improvement"}}]
  (loop [d 0 baseline nil trace []]
    (if (>= d max-depth)
      (conj trace {:round d :sealed? false :reason :max-depth})
      (let [res (step)
            m (sc/run-metrics res)
            r (try (seal-if-better! dir (str note " r" d) m baseline)
                   (catch Exception e {:sealed? false :reason :canary-failed
                                       :error (ex-message e)}))]
        (if (:sealed? r)
          (recur (inc d) m (conj trace (assoc r :round d)))
          ;; regressed or canary-broken: stop, the caller rolls back or mutates
          ;; differently — a bad generation is never a baseline
          (conj trace (assoc r :round d)))))))

(defn latest-baseline
  "The metrics of the newest sealed generation, or nil. This is what a fresh
  process resumes improving from."
  [dir]
  (:metrics (last (self/generations dir))))
