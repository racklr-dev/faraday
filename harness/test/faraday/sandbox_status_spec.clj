;; faraday.sandbox-status-spec — the writ spec for jolt.sandbox.status/status-map:
;; a warm sandbox's status must surface its egress allow-list, so sandbox_status
;; reports it. Pins the warm/egress shape so a dropped :egress can't regress
;; (that bug made the agent read allow-domains nil while the dnsmasq allow-list
;; was live).
(ns faraday.sandbox-status-spec
  (:require [jolt.sandbox.status :as s]
            [writ.spec :refer [spec ann refine law graph]]))

(spec jolt.sandbox.status {:require :tested})

(ann status-map [Any Any -> Any])

(refine Status [m Any] (map? m))

(graph status-map
  {:states {:busy Any, :status Status}
   :edges  {:busy {[status-map Any] #{:status}}}})

;; a warm VM's status surfaces its egress allow-list verbatim
(law status-map-warm-surfaces-egress
  (= {:allow-domains ["github.com"] :allow-ports [80 443]}
     (:egress (s/status-map true
                            {:ip "10.0.0.1" :tap "jolt1"
                             :egress {:allow-domains ["github.com"] :allow-ports [80 443]}}))))

;; a warm VM's status keeps ip/tap and the warm?/busy? flags
(law status-map-warm-keeps-ip-tap
  (= {:warm? true :busy? true :ip "10.0.0.1" :tap "jolt1"}
     (dissoc (s/status-map true {:ip "10.0.0.1" :tap "jolt1" :egress {}}) :egress)))

;; no VM -> cold status with no egress key
(law status-map-cold-has-no-egress
  (= {:warm? false :busy? false} (s/status-map false nil)))
