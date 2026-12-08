;; faraday.mycelium acceptance gate — the 3 scenarios of spec/mycelium.feature,
;; proven IN faraday's own deps.edn (mycelium as a git dep, jolt-lang/time for
;; java.time, vendored clojure.spec.gen.alpha + test.check for malli generation),
;; so the proof cannot drift from the integration.
(ns faraday.mycelium-gate-test
  (:require [faraday.mycelium-gate :as fm]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))
(defn check-true [label got] (check label true got))

;; Scenario 1: a two-cell pipeline computes on jolt
(let [r (fm/run-workflow)
      ids (set (map :cell-id (:mycelium/trace r)))]
  (check "pipeline result is 20" 20 (:result r))
  (check-true "trace names the double cell" (contains? ids :math/double))
  (check-true "trace names the add-ten cell" (contains? ids :math/add-ten)))

;; Scenario 2: mycelium and its shims resolve together on jolt
(check-true "deps resolve without missing-java-time/spec-gen" (fm/deps-resolve))

;; Scenario 3: run-workflow does not need the JVM-only resilience4j
(check-true "resilience4j stays off the run-workflow critical path"
            (fm/resilience-is-off-critical-path))

(println "ALL MYCELIUM ACCEPTANCE TESTS PASSED")