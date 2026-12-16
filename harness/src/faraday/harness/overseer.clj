;; faraday.harness.overseer — the pavlov overseer over the improvement chain.
;;
;; A workflow (mycelium manifest, .faraday/workflows/overseer.edn) whose cells
;; watch the generation chain as it forms and reinforce it the way a pavlov
;; loop does: a sealed generation that improved tokens-per-call is REWARDED
;; (strength proportional to the delta), a regressed or rolled-back generation
;; is QUASHED. The workflow is the batch judgment; watch! installs the live
;; subscriber so the same reactions fire the moment a seal/rollback lands on
;; the bus. Both sides speak the one topic language — the chain's events are
;; exactly what seal.clj and self.clj already publish.
(ns faraday.harness.overseer
  (:require [faraday.bus :as bus]
            [faraday.harness.seal-core :as sc]
            [mycelium.cell :as cell]))

(def rewards
  "Live reinforcement ledger: gen n -> {:reward q :quash q :reason s}. watch!
  feeds it from the bus; the workflow's judge recomputes it from the chain."
  (atom {}))

(defn- chain-events
  "The improvement-chain events, oldest first: sealed generations, rollbacks,
  and workflow finishes that carry a status."
  []
  (filter #{:image/generation-sealed :image/generation-rolled-back}
          (map :topic (bus/events))))

(defmethod cell/cell-spec :overseer/observe [_]
  {:id :overseer/observe
   :handler (fn [_resources data]
              (assoc data :observations
                     (mapv (fn [ev] {:topic (:topic ev) :payload (:payload ev)})
                           (bus/events))))
   :schema {:input [:map] :output [:map [:observations [:vector :map]]]}})

(defmethod cell/cell-spec :overseer/judge [_]
  {:id :overseer/judge
   :handler (fn [_resources data]
              (let [gens (filter #(= :image/generation-sealed (:topic %))
                                 (:observations data))
                    rollbacks (keep #(when (= :image/generation-rolled-back (:topic %))
                                       (get-in % [:payload :n]))
                                    (:observations data))
                    gmaps (map :payload gens)]
                (merge data (sc/judge-chain gmaps rollbacks))))
   :schema {:input [:map] :output [:map]}})

(defmethod cell/cell-spec :overseer/react [_]
  {:id :overseer/react
   :handler (fn [_resources data]
              (doseq [[n q] (:rewards data)]
                (bus/publish! :overseer/rewarded {:n n :strength q}))
              (doseq [[n q] (:quashes data)]
                (bus/publish! :overseer/quashed {:n n :strength q}))
              data)
   :schema {:input [:map] :output [:map]}})

(defn watch!
  "Install the live pavlov subscriber: every :image/generation-sealed whose
  metrics improved on the last sealed generation reinforces it, every
  rollback quashes. Returns the sub-id."
  []
  (bus/subscribe! :image/generation-sealed
                  (fn [ev]
                    (let [n (get-in ev [:payload :n])
                          tpc (get-in ev [:payload :metrics :tokens-per-call])
                          last-n (->> (bus/events :image/generation-sealed)
                                      (remove #(= n (get-in % [:payload :n])))
                                      (map #(get-in % [:payload :metrics :tokens-per-call]))
                                      (last))
                          q (when (and tpc last-n) (max 0 (- last-n tpc)))]
                      (when (pos? (or q 0))
                        (swap! rewards update n (fn [r] (-> (or r {}) (update :reward #(+ (or % 0) q)))))
                        (bus/publish! :overseer/rewarded {:n n :strength q}))))
                  :overseer/watch)
  (bus/subscribe! :image/generation-rolled-back
                  (fn [ev]
                    (let [n (get-in ev [:payload :n])]
                      (swap! rewards update n (fn [r] (-> (or r {}) (update :quash #(+ (or % 0) 1)))))
                      (bus/publish! :overseer/quashed {:n n :strength 1})))
                  :overseer/quash-watch)
  ;; the forge rail: a tool installed through the gate is reinforced, a
  ;; rolled-back write is quashed — same pavlov reflex, different topic.
  (bus/subscribe! :forge/tool-installed
                  (fn [ev]
                    (bus/publish! :overseer/rewarded
                                  {:tool (:name (:payload ev)) :strength 1}))
                  :overseer/forge-reward)
  (bus/subscribe! :forge/tool-rolled-back
                  (fn [ev]
                    (bus/publish! :overseer/quashed {:tool :rolled-back :strength 1}))
                  :overseer/forge-quash))
