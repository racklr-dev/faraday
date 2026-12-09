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


(ann egress-denied? [Any -> Any])

;; the sinkhole's failure signature: a non-allow-listed host resolves to
;; 0.0.0.0, so curl fails at connect ("failed to connect"), not at resolve
(law egress-denied-detects-sinkhole-connect-failure
  (e/egress-denied? {:exit 7 :stdout ""
                     :stderr "curl: (7) Failed to connect to example.com port 443 after 1 ms: Could not connect to server"}))

;; a classic refused / timed-out connection is still detected
(law egress-denied-detects-refused-and-timeout
  (and (e/egress-denied? {:exit 7 :stdout "" :stderr "curl: Connection refused"})
       (e/egress-denied? {:exit 28 :stdout "" :stderr "curl: Connection timed out"})))

;; success (exit 0) is never an egress denial
(law egress-denied-false-on-success
  (not (e/egress-denied? {:exit 0 :stdout "ok" :stderr ""})))

;; a non-network failure is not an egress denial
(law egress-denied-false-on-non-network-failure
  (not (e/egress-denied? {:exit 1 :stdout "" :stderr "syntax error near unexpected token"})))
