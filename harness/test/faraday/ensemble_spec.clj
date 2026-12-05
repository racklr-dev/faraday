;; faraday.ensemble-spec — the writ spec for faraday.ensemble.egress/egress-pairs:
;; the static settings.json sandbox.egress allow-list (domains × ports) maps to
;; the concrete (domain, port) pairs applied at sandbox boot. Pins the
;; cross-product so a dropped/empty baseline can't regress silently.
(ns faraday.ensemble-spec
  (:require [faraday.ensemble.egress :as e]
            [writ.spec :refer [spec ann law graph]]))

(spec faraday.ensemble.egress {:require :tested})

(ann egress-pairs [Any -> (List Any)])

(graph egress-pairs
  {:states {:cfg Any, :pairs (List Any)}
   :edges  {:cfg {[egress-pairs] #{:pairs}}}})

;; every domain is allowed on every port (the cross-product)
(law egress-pairs-cross-product
  (= [{:domain "github.com" :port 80} {:domain "github.com" :port 443}
      {:domain "pypi.org" :port 80}     {:domain "pypi.org" :port 443}]
     (e/egress-pairs {:allow-domains ["github.com" "pypi.org"]
                      :allow-ports [80 443]})))

;; a domain with no allowed port is unreachable
(law egress-pairs-empty-when-no-ports
  (= [] (e/egress-pairs {:allow-domains ["github.com"] :allow-ports []})))

;; no domains -> no pairs
(law egress-pairs-empty-when-no-domains
  (= [] (e/egress-pairs {:allow-domains [] :allow-ports [443]})))

;; a nil config (no egress block in settings.json) -> no pairs
(law egress-pairs-empty-when-nil
  (= [] (e/egress-pairs nil)))
