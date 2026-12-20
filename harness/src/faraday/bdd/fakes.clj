;; faraday.bdd.fakes — the shared in-memory fake machinery for the BDD step
;; definitions. The scenario state (ctx), the sandbox fakes, and the thread fakes
;; were a private cluster inside faraday.bdd.steps, referenced across every step
;; category; spinning them out keeps steps.clj under the module-size limit and
;; gives the step files one home for the test doubles. The real boot is covered
;; by the sandbox e2e tests; the real ensemble/* by the ensemble.feature
;; scenarios (which never enter with-thread-fakes).
(ns faraday.bdd.fakes
  (:require [faraday.ensemble :as ensemble]
            [jolt.sandbox :as sb]))

(defonce ctx (atom {}))

(defonce fakes-installed? (atom false))

(defonce boot-boom? (atom false))

(defonce fake-egress (atom []))

(defn install-fake-sandbox!
  "Swap jolt.sandbox/* for in-memory fakes so the OTP pool lifecycle is spec-able
  without booting a VM. Idempotent for the (sequential, short-lived) spec
  process; the real boot is covered by the sandbox e2e tests, mirroring
  hyperjay's fake-warp split. make-sandbox throws while boot-boom? is set, so a
  crash-isolation scenario can kill a worker mid-boot."
  []
  (when-not @fakes-installed?
    (alter-var-root #'sb/make-sandbox
                    (constantly (fn [opts] (if @boot-boom? (throw (ex-info "boot died" {})) {:fake true :opts opts}))))
    (alter-var-root #'sb/warm! (constantly (fn [h] :warm)))
    (alter-var-root #'sb/exec (constantly (fn [h cmd & _] {:stdout (str "ran " cmd) :stderr "" :exit 0})))
    (alter-var-root #'sb/status (constantly (fn [h] {:warm? true :ip "10.0.0.1" :tap "jolt1"})))
    (alter-var-root #'sb/add-egress! (constantly (fn [h req] (swap! fake-egress conj req) req)))
    (alter-var-root #'sb/close! (constantly (fn [h] :closed)))
    (reset! fakes-installed? true)))

;; ---- thread fakes: faraday.ensemble redefined per-step (with-redefs) so the
;; thread store is spec-able without KVM. Scoped per step, so ensemble.feature
;; scenarios (which call the real ensemble/*) are unaffected.
(def thr-acquires (atom []))
(def thr-handles (atom {}))
(def thr-hibernates (atom {}))
(def thr-restores (atom []))
(def thr-execs (atom []))
(def thr-next-id (atom 0))

(defn thr-fake-acquire [_ boot-opts]
  (let [id (str "h" (swap! thr-next-id inc))]
    (swap! thr-acquires conj boot-opts)
    (swap! thr-handles assoc id id)
    id))

(defn thr-fake-release [_ pid] :released)

(defn thr-fake-hibernate [_ pid]
  (let [snap (str "snap_" pid)] (swap! thr-hibernates assoc snap pid) snap))

(defn thr-fake-restore [_ snap]
  (swap! thr-restores conj snap) (get @thr-hibernates snap))

(defn thr-fake-exec [_ cmd & _]
  (swap! thr-execs conj cmd) {:exit 0 :stdout "ok" :stderr ""})

(defn with-thread-fakes [f]
  (with-redefs [ensemble/acquire thr-fake-acquire
                ensemble/release thr-fake-release
                ensemble/hibernate thr-fake-hibernate
                ensemble/restore thr-fake-restore
                ensemble/exec thr-fake-exec]
    (f)))
