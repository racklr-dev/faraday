;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.plane-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx]]
            [faraday.bdd.support :refer [p-q plane-req parse-long!]]
            [faraday.core :as plane]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- plane: the gate (Cedar auth + admission budget) ----
   [#"^Given a plane with budget cpu (.+) mem (.+) and a permit-all policy$"
    (fn [cpu mem]
      (swap! ctx assoc :plane (plane/new-plane
                                {:budget {:cpu (parse-long! cpu) :mem-mb (parse-long! mem)}
                                 :policy-set {:policies ["permit(principal, action, resource);"]
                                              :schema {} :entities []}}))
      true)]
   [#"^Given a plane with budget cpu (.+) mem (.+) permitting only (.+)$"
    (fn [cpu mem who]
      (swap! ctx assoc :plane (plane/new-plane
                                {:budget {:cpu (parse-long! cpu) :mem-mb (parse-long! mem)}
                                 :policy-set {:policies [(str "permit(principal == Agent::" p-q who p-q ", action, resource);")]
                                              :schema {} :entities []}}))
      true)]
   [#"^When (.+) gates a cpu (.+) request( with a timeout)?$"
    (fn [who cpu timeout?]
      (let [req (plane-req who (parse-long! cpu))
            req (if timeout? (assoc req :timeout-ms 120) req)
            r (try {:result (plane/gate (:plane @ctx) req)}
                   (catch Exception e {:error (ex-data e)}))]
        (swap! ctx assoc :gate (:result r) :gate-error (:error r))
        true))]
   [#"^Then the plane is an open gate$"
    (fn [] (assert! (and (map? (:plane @ctx)) (map? (:authorizer (:plane @ctx))))
                    "plane is not an open gate"))]
   [#"^Then the gate decides (.+)$"
    (fn [d] (assert! (= (keyword d) (:decision (:gate @ctx)))
                     (str "gate decision: " (pr-str (:gate @ctx)))))]
   [#"^Then the grant is granted$"
    (fn [] (assert! (= "granted" (get-in (:gate @ctx) [:permit :status])) "grant not granted"))]
   [#"^Then the plane used cpu (.+) mem (.+)$"
    (fn [cpu mem]
      (assert! (= {:cpu (parse-long! cpu) :mem-mb (parse-long! mem)}
                  (:used (plane/stats (:plane @ctx))))
               (str "budget used: " (pr-str (plane/stats (:plane @ctx))))))]
   [#"^When the permit is released$"
    (fn [] (swap! ctx assoc :release (plane/release (:plane @ctx) (get-in (:gate @ctx) [:permit]))) true)]
   [#"^Then the release is released$"
    (fn [] (assert! (= "released" (:status (:release @ctx))) "release not released"))]
   [#"^Then the gate (?:is denied with|throws) (.+)$"
    (fn [typ] (assert! (= (keyword typ) (:type (:gate-error @ctx)))
                       (str "gate error: " (pr-str (:gate-error @ctx)))))]
   [#"^When the plane is closed$"
    (fn [] (swap! ctx assoc :closed (plane/close! (:plane @ctx))) true)]
   [#"^Then closing returns nil$"
    (fn [] (assert! (nil? (:closed @ctx)) "close! did not return nil"))]
  ])
