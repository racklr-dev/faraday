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


(def network-fail-re
  "The stderr/stdout signatures of a blocked network request: DNS failures,
  connection timeouts/refusals, and the sinkhole's 'failed to connect' (the
  DNS gate resolves a non-allow-listed host to 0.0.0.0, so curl fails at
  connect, not at resolve)."
  #"(?i)(failed to connect|could not connect|connection (timed out|refused)|could not resolve|network (is )?unreachable|no route to host|temporary failure in name resolution|name or service not known|getaddrinfo|resolve host)")

(defn egress-denied?
  "Whether an exec result r {:exit :stdout :stderr} is an egress denial: a
  non-zero exit whose output carries a network-failure signature. Pure."
  [r]
  (let [exit (:exit r)]
    (and (number? exit) (not (zero? exit))
         (re-find network-fail-re (str (:stdout r) " " (:stderr r))))))
