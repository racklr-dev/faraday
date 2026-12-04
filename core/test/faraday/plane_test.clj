;; faraday-core spec proof: the gate (Cedar authorization + admission
;; budget), driven as clojure.test deftests over the real cedar/admission
;; engine. The vars are named by spec/plane.feature via @covered-by-test.
;; Run: cd faraday-core && jolt run test/faraday/plane_test.clj
(ns faraday.plane-test
  (:require [faraday.core :as plane]
            [clojure.test :refer [deftest is use-fixtures]]))

(def q (str (char 34)))

(defn req [principal-id cpu]
  {:request-id (str "req_" principal-id)
   :principal {:type "Agent" :id principal-id}
   :action {:type "Action" :id "exec"}
   :resource {:type "Image" :id "oci://example/distroless@sha256:abc"}
   :context {:egress {:dns ["1.1.1.1"] :allow-cidrs ["1.1.1.1/32"]
                      :host-gateway true :default "deny"}}
   :owner (str "thr_" principal-id)
   :cost {:cpu cpu :mem-mb 512}
   :priority 0
   :timeout-ms 0})

(defn permit-all-plane [budget]
  (plane/new-plane {:budget budget
                    :policy-set {:policies ["permit(principal, action, resource);"]
                                 :schema {}
                                 :entities []}}))

(defn scoped-plane [budget who]
  (plane/new-plane {:budget budget
                    :policy-set {:policies [(str "permit(principal == Agent::" q who q
                                                ", action, resource);")]
                                 :schema {}
                                 :entities []}}))

(deftest new-plane-returns-an-open-gate
  (let [p (permit-all-plane {:cpu 2 :mem-mb 1024})]
    (try
      (is (map? p))
      (is (map? (:authorizer p)))
      (finally (plane/close! p)))))

(deftest permit-all-gate-admits-charges-and-releases
  (let [p (permit-all-plane {:cpu 2 :mem-mb 1024})]
    (try
      (let [r (plane/gate p (req "alice" 1))]
        (is (= :allow (:decision r)))
        (is (= "granted" (get-in r [:permit :status])))
        (is (= {:cpu 1 :mem-mb 512} (:used (plane/stats p))))
        (let [rel (plane/release p (:permit r))]
          (is (= "released" (:status rel)))
          (is (= {:cpu 0 :mem-mb 0} (:used (plane/stats p))))))
      (finally (plane/close! p)))))

(deftest scoped-policy-decides-by-principal-identity
  (let [p (scoped-plane {:cpu 2 :mem-mb 1024} "alice")]
    (try
      (is (= :allow (:decision (plane/gate p (req "alice" 1)))))
      (let [e (try (plane/gate p (req "bob" 1)) ::no-throw
                   (catch Exception ex ex))]
        (is (instance? Exception e))
        (is (= :policy-deny (:type (ex-data e)))))
      (finally (plane/close! p)))))

(deftest budget-still-binds-after-policy
  (let [p (permit-all-plane {:cpu 1 :mem-mb 512})]
    (try
      (plane/gate p (req "alice" 1))
      (let [e (try (plane/gate p (assoc (req "eve" 1) :timeout-ms 120)) ::no-throw
                   (catch Exception ex ex))]
        (is (instance? Exception e))
        (is (= :admission-denied (:type (ex-data e)))))
      (finally (plane/close! p)))))

(deftest close-is-idempotent-and-gates-the-plane
  (let [p (permit-all-plane {:cpu 2 :mem-mb 1024})]
    (is (nil? (plane/close! p)))
    (let [e (try (plane/gate p (req "alice" 1)) ::no-throw
                 (catch Exception ex ex))]
      (is (instance? Exception e))
      (is (= :plane-closed (:type (ex-data e)))))))
