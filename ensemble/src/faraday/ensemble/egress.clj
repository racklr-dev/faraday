;; faraday.ensemble.egress — the pure egress allow-list sizing: the static
;; settings.json sandbox.egress block (allow-domains × allow-ports) maps to the
;; concrete (domain, port) pairs applied at sandbox boot. Kept pure (no interop)
;; so writ can check the cross-product and a dropped/empty baseline can't
;; regress silently.
(ns faraday.ensemble.egress)

(defn egress-pairs
  "The (domain, port) allow-pairs from a static egress config
  {:allow-domains [...] :allow-ports [...]}: the cross-product (every domain
  on every port). Empty when either list is empty or the config is nil. This
  is the boot-time baseline the settings.json sandbox.egress block supplies;
  the HITL /allow adds pairs beyond it."
  [{:keys [allow-domains allow-ports]}]
  (for [d allow-domains
        p allow-ports]
    {:domain d :port p}))
