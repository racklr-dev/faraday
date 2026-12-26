;; faraday.harness.overseer — the pavlov bus seam under writ.
(ns faraday.overseer-spec
  (:require [faraday.bus :as bus]
            [faraday.harness.overseer :as ov]))

(spec faraday.harness.overseer {:require :tested}

  (law improved-generation-reinforces
    (ov/watch!)
    (bus/publish! :image/generation-sealed {:n 1 :metrics {:tokens-per-call 10}})
    (bus/publish! :image/generation-sealed {:n 2 :metrics {:tokens-per-call 5}})
    (true? (some #(= :overseer/rewarded (:topic %)) (bus/events))))

  (law rollback-quashes
    (ov/watch!)
    (bus/publish! :image/generation-rolled-back {:n 9})
    (true? (some #(= :overseer/quashed (:topic %)) (bus/events)))))
