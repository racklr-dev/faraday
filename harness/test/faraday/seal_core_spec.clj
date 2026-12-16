;; faraday.seal-core-spec — writ laws for the pure seal-policy core: the
;; efficiency measure, the regression test, and the pavlov chain judgment.
(ns faraday.seal-core-spec
  (:require [faraday.harness.seal-core :as sc]
            [writ.spec :refer [spec ann law]]))

(spec faraday.harness.seal-core {:require :tested})

(ann run-metrics [Any -> Any])
(ann regressed? [Any Any -> Any])
(ann judge-chain [(Vec Any) (Vec Any) -> Any])

;; a run with two tool-calls and 100 tokens measures 50 tokens per call
(law measures-tokens-per-call
  (= {:tool-calls 2 :tokens 100 :tokens-per-call 50}
     (sc/run-metrics {:transcript [{:role :tool-call} {:role :tool-call}]
                      :usage {:total_tokens 100}})))

;; a run with no tool-calls has nothing to divide: tokens-per-call is nil
(law no-calls-no-rate
  (nil? (:tokens-per-call (sc/run-metrics {:transcript [] :usage {:total_tokens 10}}))))

;; a nil baseline (the first seal) never regresses
(law first-seal-never-regresses
  (false? (sc/regressed? nil {:tokens-per-call 50})))

;; fewer tokens per call than the baseline is improvement, not regression
(law improvement-is-not-regression
  (false? (sc/regressed? {:tokens-per-call 50} {:tokens-per-call 40})))

;; more tokens per call than the baseline regresses
(law waste-is-regression
  (true? (sc/regressed? {:tokens-per-call 40} {:tokens-per-call 50})))

;; a chain 50 -> 40 rewards gen 2 by the delta of 10
(law improvement-rewards-the-later-generation
  (= {2 10} (:rewards (sc/judge-chain [{:n 1 :metrics {:tokens-per-call 50}}
                                       {:n 2 :metrics {:tokens-per-call 40}}] []))))

;; a chain 40 -> 50 quashes gen 2 by the delta
(law regression-quashes-the-later-generation
  (= {2 10} (:quashes (sc/judge-chain [{:n 1 :metrics {:tokens-per-call 40}}
                                       {:n 2 :metrics {:tokens-per-call 50}}] []))))

;; a rollback quashes by 1 regardless of metrics
(law rollback-quashes-by-one
  (= {3 1} (:quashes (sc/judge-chain [] [3]))))
