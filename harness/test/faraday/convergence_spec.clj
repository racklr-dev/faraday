;; faraday.harness.convergence — the loop's no-progress enforcement under writ.
(ns faraday.convergence-spec
  (:require [faraday.harness.convergence :as cv]))

(ann converge-decision [Any Any -> Any])
(ann dedup-decision [Any Any -> Any])

(spec faraday.harness.convergence {:require :tested}

  (law converge-none-until-cap
    (= :none (cv/converge-decision 2 5)))

  (law converge-force-at-cap
    (= :force (cv/converge-decision 5 5)))

  (law converge-monotonic
    (= :force (cv/converge-decision 9 5)))

  (law dedup-replay-then-refuse
    (and (= :replay (cv/dedup-decision 1 3))
          (= :refuse (cv/dedup-decision 3 3)))))
