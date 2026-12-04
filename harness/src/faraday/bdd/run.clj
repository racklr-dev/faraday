;; faraday.bdd.run — the faraday BDD entry point. A thin -main over the
;; reusable jolt.gherkin engine (spun out of hyperjay): it hands faraday's step
;; definitions + the spec/ dir to jolt.gherkin/run!, and exits non-zero when any
;; step fails or is undefined so `make ci` is a real gate.
;;   Run: make spec   (or)  cd harness && jolt run -m faraday.bdd.run ../spec
(ns faraday.bdd.run
  (:require [jolt.gherkin :as g]
            [faraday.bdd.steps :as steps]))

(defn -main [& [dir]]
  (let [counts (g/run! steps/defs (or dir "spec"))]
    (when (pos? (+ (:fail counts 0) (:undefined counts 0)))
      (System/exit 1))
    nil))
