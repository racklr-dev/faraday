;; faraday.ensemble — faraday's sandboxing, re-expressed as Erlang/OTP on top of
;; jlt-commons/ensemble (actors + gen_server + supervisors + applications on
;; jolt's native fibers).
;;
;; The mapping we stop hand-rolling and inherit from 30 years of OTP:
;;
;;   one warm sandbox VM (jolt.sandbox)   = one gen_server worker
;;   the pool (acquire/release/LRU)        = a :simple-one-for-one supervisor
;;                                             + a registry for reuse-by-key
;;   admission / fail-closed               = the child's init guard + :restart
;;   idle-sandbox suspension               = :hibernate (in-memory) and
;;                                             passivate! (jolt.image -> .jimg)
;;   self-improvement (reflect/eval/check) = a supervisor tree of workers
;;
;; passivate! is the fasl/jimg seam: the sandbox worker's resume continuation is
;; written with jolt.image and read back on the next exec, exactly the primitive
;; faraday.harness.image already wraps.
(ns faraday.ensemble
  (:require [ensemble.gen-server :as gs]
            [ensemble.supervisor :as sup]
            [ensemble.application :as app]
            [ensemble.actor :as act]
            [ensemble.registry :as registry]
            [jolt.sandbox :as sb]))

;; -- the sandbox worker --------------------------------------------------------
;; One warm VM = one gen_server. The state is the jolt.sandbox handle plus the
;; live egress allow-list. Boot is lazy (first :exec), matching today's pool;
;; :warm! on init is the eager variant.

(defrecord Sandbox [opts]
  gs/Server
  (init [_]
    ;; TODO: (sb/make-sandbox opts) here to boot eagerly, or nil for lazy boot.
    ;; Fail fast here (admission + KVM preflight) and return [:stop reason]
    ;; so the supervisor sees a clean start error instead of a half-live VM.
    [:ok {:handle nil :egress {:allow-domains [] :allow-ports []}}])
  (handle-call [this req _from {:keys [handle] :as st}]
    (case (first req)
      :warm  ;; boot eagerly (idempotent)
      [:reply :warm (assoc st :handle (or handle (sb/make-sandbox (:opts this))))]
      :exec  ;; run a command on the VM
      (let [h (or handle (sb/make-sandbox (:opts this)))
            r (sb/exec h (second req))]
        [:reply r (assoc st :handle h)])
      :status
      [:reply (sb/status handle) st]
      :add-egress
      [:reply (sb/add-egress! handle (second req)) st]
      ;; unknown call -> [:reply {:error :unknown-request} st], as OTP
      [:reply {:status :error :error (str "unknown " (pr-str req))} st]))
  (handle-cast [_ _ st] [:noreply st])
  (handle-info [_ _ st] [:noreply st])
  (terminate [_ _reason {:keys [handle]}]
    (when handle (try (sb/close! handle) (catch Exception _ nil)))))

(defn start-sandbox [opts & {:as start-opts}]
  (gs/start-link (->Sandbox opts) (merge {:trap true} start-opts)))

;; -- the pool = a :simple-one-for-one supervisor ------------------------------
;; One spec as a template; (sup/start-child! pool args) boots a sandbox for a
;; key (image/cache-dir). Reuse/LRU is a registry of live sandbox pids keyed by
;; the boot-opts; the supervisor only owns restart + shutdown semantics.

(defn start-pool [opts]
  ;; :simple-one-for-one: one spec as a template; start-child! boots a sandbox
  ;; per key. TODO: a registry for key->pid reuse + an admission hook in init.
  (sup/start {:strategy :simple-one-for-one :intensity 3 :period 10}
             [{:id :sandbox
               :start (fn [boot-opts] (start-sandbox (merge opts boot-opts)))
               :restart :transient
               :shutdown 5000
               :type :worker}]))

(defn acquire [pool boot-opts]
  ;; TODO: registry lookup by key first; else boot a fresh sandbox child.
  ;; Returns the child actor; the caller execs through it via gs/call!.
  (sup/start-child! pool [boot-opts]))

(defn exec [sandbox-pid cmd]
  (gs/call! sandbox-pid [:exec cmd]))

(defn status [sandbox-pid]
  (gs/call! sandbox-pid [:status]))

(defn add-egress [sandbox-pid req]
  (gs/call! sandbox-pid [:add-egress req]))

;; -- the application ----------------------------------------------------------

(defn application-spec [opts]
  {:name :faraday.sandbox
   :applications []
   :type :permanent
   :start (fn [] (start-pool opts))
   :stop (fn [_] :ok)})

(defn start! [opts]
  (app/load! (application-spec opts))
  (app/start! :faraday.sandbox))

;; -- self-improvement as a supervised tree ------------------------------------
;; A hangup (fault/stall) raises an exit signal; the supervisor restarts the
;; :reflect worker, which distills a structured improvement note and passivates
;; itself (jolt.image) until the next hangup. eval_self + checkpoint are their
;; own :transient workers so a bad self-edit can't take the tree down.

(defn start-improvement-tree []
  ;; TODO: three children under a :one-for-one supervisor:
  ;;   :reflect    (gen_server that distills a hangup -> improvement note)
  ;;   :eval       (:transient; applies eval_self + validate-harness!)
  ;;   :checkpoint (:transient; checkpoint! the world image)
  (sup/start {:strategy :one-for-one} []))
