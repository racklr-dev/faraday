;; faraday.bdd.run — the faraday BDD entry point. A thin -main over the
;; reusable tbd engine (spun out of hyperjay): it hands faraday's step
;; definitions + the spec/ dir to tbd/run!, and exits non-zero when any
;; step fails or is undefined so `make ci` is a real gate.
;;   Run: make spec   (or)  cd harness && jolt run -m faraday.bdd.run ../spec
(ns faraday.bdd.run
  (:require [tbd :as g]
            [faraday.bdd.steps :as steps]))

(defn -main [& [dir]]
  (let [counts (g/run! steps/defs (or dir "spec"))]
    (when (pos? (+ (:fail counts 0) (:undefined counts 0)))
      (.halt (Runtime/getRuntime) 1))
    ;; force exit: pty/rpc reader threads are non-daemon and would hang the JVM
    (.halt (Runtime/getRuntime) 0)))
