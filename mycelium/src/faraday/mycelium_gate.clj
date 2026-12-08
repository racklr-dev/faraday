;; faraday.mycelium-gate — the mycelium workflow graph in faraday's own
;; project. This is Band A's acceptance gate: prove mycelium (a pure-Clojure
;; tool-call graph) resolves AND computes on jolt inside faraday's deps.edn,
;; not a /tmp probe, so the proof cannot drift from the integration. See
;; spec/mycelium.feature. Distinct from agent's faraday.mycelium (the real
;; dispatch-bridge integration).
(ns faraday.mycelium-gate
  (:require [mycelium.core :as myc]
            [mycelium.cell :as cell]))

;; The two cells the acceptance gate exercises: double x, then add ten.
(defmethod cell/cell-spec :math/double [_]
  {:id :math/double
   :handler (fn [_resources data] (assoc data :result (* 2 (:x data))))
   :schema {:input [:map [:x :int]] :output [:map [:result :int]]}})

(defmethod cell/cell-spec :math/add-ten [_]
  {:id :math/add-ten
   :handler (fn [_resources data] (assoc data :result (+ 10 (:result data))))
   :schema {:input [:map [:result :int]] :output [:map [:result :int]]}})

(defn run-workflow
  "Run the two-cell double/add-ten pipeline from x=5, returning the full result
  map (spec/mycelium.feature asserts :result is 20 and :trace names both cells)."
  []
  (myc/run-workflow {:cells {:start :math/double :add :math/add-ten}
                     :pipeline [:start :add]}
                    {} {:x 5}))

(defn deps-resolve
  "Whether mycelium and its shims resolve together on jolt: the git dep
  (mycelium.core), the vendored clojure.spec.gen.alpha, and malli (which needs
  the java.time classes jolt-lang/time provides). A missing-java-time or
  missing-spec-gen error would have failed the require far above."
  []
  (and (some? (find-ns 'faraday.mycelium-gate))
       (some? (find-ns 'mycelium.core))
       (some? (find-ns 'clojure.spec.gen.alpha))
       (some? (find-ns 'malli.core))))

(defn resilience-is-off-critical-path
  "Whether run-workflow computes without the JVM-only resilience4j: its classes
  are not loadable on jolt, yet the plain-cell pipeline (no :resilience policy)
  still returns 20. Per-cell resilience is realized on faraday's model-agent
  ladder, not resilience4j."
  []
  (let [not-loadable? (try (Class/forName "io.github.resilience4j.circuitbreaker.CircuitBreakerConfig")
                           false (catch ClassNotFoundException _ true))]
    (and not-loadable? (= 20 (:result (run-workflow))))))