;; faraday.shutdown-spec — the writ spec for faraday.harness.shutdown. States
;; the clean-exit invariant: every started resource must be stopped, else it
;; leaks and keeps the process alive after "bye".
(ns faraday.shutdown-spec
  (:require [faraday.harness.shutdown :as sd]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.harness.shutdown {:require :tested})

(ann leaked [(List Keyword) (List Keyword) -> (List Keyword)])
(ann leaked-count [(List Keyword) (List Keyword) -> Nat])

(graph leaked-count
  {:states {:started (List Keyword), :leaks Nat}
   :edges  {:started {[leaked-count (List Keyword)] #{:leaks}}}})

;; stopping every started resource is a clean exit
(law clean-exit-leaks-nothing
  (and (empty? (sd/leaked [:sampler] [:sampler]))
       (= 0 (sd/leaked-count [:sampler] [:sampler]))))

;; a started resource that was never stopped leaks
(law unstopped-resource-is-a-leak
  (and (= [:gateway] (sd/leaked [:sampler :gateway] [:sampler]))
       (= 1 (sd/leaked-count [:sampler :gateway] [:sampler]))))

;; stop order does not matter: everything stopped is nothing leaked
(law stop-order-is-irrelevant
  (empty? (sd/leaked [:sampler :gateway] [:gateway :sampler])))

;; the leaked list keeps the started order (minus the stopped)
(law leaked-preserves-started-order
  (= [:sampler :gateway] (sd/leaked [:sampler :gateway :demo] [:demo])))

;; the leak count is always non-negative and never exceeds the started count
(law leak-count-is-bounded
  (forall [s (List Keyword) t (List Keyword)]
    (<= 0 (sd/leaked-count s t) (count s))))
