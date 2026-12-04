;; faraday.core.request — the pure request-shaping half of the plane gate:
;; shell-quoting an argv into one guest command, and normalizing an Egress
;; Contract to Cedar-safe attribute keys. Kept free of records (def/defn only)
;; so writ can check these transformations; faraday.core reuses them.
(ns faraday.core.request
  (:require [clojure.string :as str]))

(defn shell-quote
  "Single-quote one argv element for the guest shell."
  [s]
  (let [q "'" dq (str (char 34))]
    (str q (str/replace (str s) q (str q dq q dq q)) q)))

(defn argv->command
  "Shell-quote a Sandbox Request argv into one command string for microvm/exec."
  [argv]
  (str/join " " (map shell-quote argv)))

(defn ->cedar-egress
  "Normalize a SPEC section 4 Egress Contract to Cedar-safe attribute keys
  (Cedar attribute names are identifiers, so hyphens become underscores)."
  [e]
  (when e
    (->> {:egress_id (:egress-id e)
          :dns (:dns e)
          :allow_cidrs (:allow-cidrs e)
          :deny_cidrs (:deny-cidrs e)
          :host_gateway (:host-gateway e)
          :default (:default e)}
         (remove (fn [[_ v]] (nil? v)))
         (into {}))))
