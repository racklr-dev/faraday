;; faraday.ensemble — faraday's sandboxing, re-expressed as Erlang/OTP on top of
;; jlt-commons/ensemble (actors + gen_server + supervisors + applications on
;; jolt's native fibers).
;;
;;   one warm sandbox VM (jolt.sandbox)  = one Sandbox gen_server (a worker)
;;   the pool (acquire/release/LRU)       = one SandboxPool gen_server that
;;                                           manages a :simple-one-for-one
;;                                           supervisor of sandbox workers
;;   admission / fail-closed              = :admission fn checked before boot
;;   crash / recycle                      = the supervisor's restart strategy
;;   idle-sandbox suspension              = :hibernate / passivate! (jolt.image)
;;
;; passivate! is the fasl/jimg seam: the worker's resume continuation is written
;; with jolt.image and read back on the next exec, the primitive
;; faraday.harness.image already wraps.
(ns faraday.ensemble
  (:require [ensemble.gen-server :as gs]
            [ensemble.supervisor :as sup]
            [ensemble.application :as app]
            [ensemble.actor :as act]
            [ensemble.logger :as logger]
            [faraday.ensemble.egress :as egress]
            [jolt.sandbox :as sb]
            [clojure.string :as str]))

;; -- runtime reports -> a log file (never stderr) -----------------------------
;; ensemble.logger prints gen-server terminate / crash / supervisor reports to
;; *err*, which garbles the glimmer-tui terminal. Redirect them to an error.log
;; under ~/.cache/faraday so the TUI stays clean and the reports stay inspectable.

(def ^:private default-report-log
  (str (System/getProperty "user.home") "/.cache/faraday/error.log"))

(defn install-report-handler!
  "Redirect ensemble's runtime reports to a log file (append), so they never
  write to the terminal. Returns the handler path."
  ([] (install-report-handler! default-report-log))
  ([path]
   (logger/set-handler!
    (fn [report]
      (try
        (.mkdirs (.getParentFile (java.io.File. path)))
        (spit path (str "[" (System/currentTimeMillis) "] "
                        (name (:level report :error)) " "
                        (name (:kind report :report))
                        " " (pr-str (dissoc report :level :kind)) "\n")
              :append true)
        (catch Throwable _ nil))))
   path))

(install-report-handler!)

;; -- run_<lang> code-tool helpers (self-contained so the module is leaf) -------

(def language-runners
  "run_<lang> code-eval tools: name -> {:prefix [exe arg...] :ext \"ext\"}."
  {"run_jolt" {:prefix ["jolt" "run"] :ext "clj"}})

(defn run-code-tool? [name]
  (contains? language-runners name))

(defn run-code-argv
  "Write inline `code` for a run_* tool to a scratch file under `workspace` and
  return {:argv [runner .. path] :path path}."
  [name code workspace]
  (let [{:keys [prefix ext]} (get language-runners name)
        dir (str workspace "/.faraday/scratch")
        path (str dir "/" name "-" (subs (str (java.util.UUID/randomUUID)) 0 8) "." ext)]
    (.mkdirs (java.io.File. dir))
    (spit path (str code))
    {:argv (into (vec prefix) [path]) :path path}))

(defn req-mount->boot [{:keys [host-path tag guest readonly]}]
  (when-not (and tag (seq tag))
    (throw (ex-info "request mount requires a non-empty :tag" {:mount {:host-path host-path :tag tag}})))
  {:host host-path
   :guest (or guest (str "/mnt/" tag))
   :tag tag
   ;; UC5: normalize absent :readonly to false, matching the writ-proven pure
   ;; faraday.mycelium/mount->boot (whose law pins a missing :readonly to
   ;; :readonly? false, not nil).
   :readonly? (boolean readonly)})

(def default-image
  "The image a pool boots when neither the request nor pool-opts carries a
  usable :image. The chat drop-in wires no :image at all, and a nil/blank one
  used to reach the registry as /v2/library//manifests/latest (an opaque 401
  'registry GET failed' that killed the worker mid-turn)."
  "alpine:3.20")

(defn- usable-image [& candidates]
  (some (fn [i] (when (and (some? i) (not (str/blank? (str i)))) i)) candidates))

(defn request->boot-opts
  "Map a faraday-contracts Sandbox Request to jolt-microvm start! opts, merged
  over pool-opts (the image/cache-dir/arch defaults the pool boots with). A
  blank-string request :image does NOT override the pool default (blank is
  truthy to `or`), and no image anywhere falls back to `default-image`."
  [pool-opts request]
  (cond-> {:image (or (usable-image (:image request) (:image pool-opts)) default-image)
           :cache-dir (:cache-dir pool-opts)
           :project-dir (or (:project-dir pool-opts)
                            (System/getenv "FARADAY_HARNESS_DIR")
                            (System/getProperty "user.dir"))}
    (:arch pool-opts) (assoc :arch (:arch pool-opts))
    (:cpu request)    (assoc :cpus (:cpu request))
    (:mem-mb request) (assoc :memory-mib (:mem-mb request))
    (seq (:mounts request)) (assoc :mounts (mapv req-mount->boot (:mounts request)))))

;; -- the sandbox worker --------------------------------------------------------
;; One warm VM = one gen_server. Boot is lazy (first :exec); :warm! on init is
;; the eager variant. An :admission fn (in opts) that returns falsy stops init
;; with :admission-denied, which a supervisor reports as a clean start-error.

(defrecord Sandbox [opts]
  gs/Server
  (init [this]
    (let [admit (:admission (:opts this))]
      (cond
        (and admit (not (admit (:opts this)))) [:stop :admission-denied]
        ;; fail fast with a clear reason instead of a registry 401 deep in the
        ;; oci layer (library//manifests/latest = empty image)
        (not (seq (str (:image (:opts this)))))
        [:stop {:reason :bad-image :message "sandbox opts missing :image"}]
        :else [:ok {:handle nil :egress {:allow-domains [] :allow-ports []}}])))
  (handle-call [this req _from {:keys [handle] :as st}]
    (case (first req)
      :warm
      ;; boot the VM eagerly (make-sandbox is just the lazy record; warm!
      ;; actually boots via vm/start!), so a boot failure surfaces now
      (let [h (or handle (sb/make-sandbox (:opts this)))]
        (sb/warm! h)
        ;; apply the static egress baseline from settings.json so the sandbox
        ;; is not fail-closed when the operator configured an allow-list
        (doseq [ep (egress/egress-pairs (:egress (:opts this)))]
          (sb/add-egress! h ep))
        [:reply :warm (assoc st :handle h)])
      :exec
      ;; the SSH exec is blocking (Process.waitFor + stream deref); run it on a
      ;; plain Java thread and reply! later, so it never parks this fiber while
      ;; its carrier holds a counted lock (jolt-lock-wait)
      (let [cmd (second req)
            h (or handle (sb/make-sandbox (:opts this)))]
        (doto (Thread. (fn []
                         (try (gs/reply! _from (sb/exec h cmd))
                              (catch Throwable e
                                (gs/reply! _from {:stdout ""
                                                 :stderr (or (ex-message e) "exec failed")
                                                 :exit 1})))))
          (.setDaemon true)
          (.start))
        [:noreply (assoc st :handle h)])
      :status
      [:reply (if handle (sb/status handle) {:warm? false :busy? false}) st]
      :add-egress
      [:reply (if handle
                (sb/add-egress! handle (second req))
                {:status :error :error "sandbox not booted"}) st]
      :hibernate
      ;; snapshot the VM's rootfs to disk, stop it, keep only the name
      (let [snap (second req)]
        (when handle (try (sb/save-snapshot! handle snap) (catch Exception _ nil)))
        (when handle (try (sb/close! handle) (catch Exception _ nil)))
        [:reply snap (assoc st :handle nil)])
      [:reply {:status :error :error (str "unknown " (pr-str req))} st]))
  (handle-cast [_ _ st] [:noreply st])
  (handle-info [_ _ st] [:noreply st])
  (terminate [_ _reason {:keys [handle]}]
    (when handle (try (sb/close! handle) (catch Exception _ nil)))))

(defn start-sandbox [opts & {:as start-opts}]
  (gs/start-link (->Sandbox opts) (merge {:trap true} start-opts)))

;; -- the pool = a manager gen_server over a supervisor ------------------------
;; The pool serializes acquire/release through its mailbox (concurrency-safe),
;; keys the warm set by the boot-opts, reuses the most-recently-released warm
;; sandbox for a key, and evicts the LRU warm sandbox past :max-warm.

(defn- lru-key [warm]
  (first (apply min-key (fn [[_ v]] (:stamp v)) warm)))

(defn- evict-lru [st]
  (if (> (count (:warm st)) (:max-warm st))
    (let [k (lru-key (:warm st))
          pid (get-in st [:warm k :pid])]
      (try (sup/terminate-child! (:sup st) pid) (catch Exception _ nil))
      (update st :warm dissoc k))
    st))

(defrecord SandboxPool [opts]
  gs/Server
  (init [this]
    (let [sup (sup/start {:strategy :simple-one-for-one :intensity 3 :period 10}
                         [{:id :sandbox
                           :start (fn [bo] (start-sandbox (merge (:opts this) bo)
                                                          :passivate-after (:passivate-after (:opts this))))
                           :restart :transient
                           :shutdown 5000
                           :type :worker}])]
      [:ok {:sup sup
            :warm {} :busy {} :snapshots {} :stamp 0
            :max-warm (or (:max-warm (:opts this)) 4)
            :admission (:admission (:opts this))}]))
  (handle-call [this req _from st]
    (case (first req)
      :acquire
      (let [key (second req)
            ;; a crashed worker is restarted by the supervisor under a NEW pid;
            ;; its dead pid would sit in :busy forever, leaking the slot until
            ;; the pool reads pool-full. Prune dead pids before counting.
            st (update st :busy
                        (fn [b] (into {} (filter (fn [[pid _]] (act/alive? pid)) b))))
            ;; default-image is the floor: a usable explicit :image (request
            ;; or pool opts) wins; a missing OR BLANK one ("" was truthy to
            ;; `or`) never reaches the VM as nil/empty.
            boot-opts (assoc (merge (:opts this) key)
                             :image (or (usable-image (:image key)
                                                      (:image (:opts this)))
                                        default-image)
                             ;; project-dir must be a dir with a deps.edn (the
                             ;; runner subprocess spawns there); a nil one NPEs
                             ;; in jolt.microvm.spawn/spawn-runner!. The harness
                             ;; dir (FARADAY_HARNESS_DIR) is the right default —
                             ;; it has jolt-microvm on its classpath; the cwd
                             ;; (faraday root) has :paths [] and no jolt-microvm.
                             :project-dir (or (:project-dir (merge (:opts this) key))
                                              (System/getenv "FARADAY_HARNESS_DIR")
                                              (System/getProperty "user.dir")))]
        (cond
          (and (:admission st) (not ((:admission st) boot-opts)))
          [:reply {:error :admission-denied} st]

          (contains? (:warm st) key)
          (let [pid (get-in st [:warm key :pid])]
            [:reply pid (-> st (update :warm dissoc key) (assoc-in [:busy pid] key))])

          (< (+ (count (:busy st)) (count (:warm st))) (:max-warm st))
          (let [pid (sup/start-child! (:sup st) [boot-opts])]
            [:reply pid (assoc-in st [:busy pid] key)])

          :else
          [:reply {:error :pool-full} st]))

      :release
      (let [pid (second req)
            key (get-in st [:busy pid])]
        (if key
          (let [stamp (inc (:stamp st))]
            [:reply :ok (evict-lru (-> st
                                       (update :busy dissoc pid)
                                       (assoc-in [:warm key] {:pid pid :stamp stamp})
                                       (assoc :stamp stamp)))])
          [:reply {:error :not-held} st]))

      :destroy
      ;; Terminate the worker for a pid: its terminate closes the sandbox, which
      ;; stops the VM and releases its rootfs. Unlike :release, which only moves
      ;; the slot to warm and leaves the guest holding its RAM, this frees it —
      ;; which is what a memory reconfigure needs, since libkrun sets RAM at boot
      ;; and has no resize.
      (let [pid (second req)
            key (or (get-in st [:busy pid])
                    (some (fn [[k v]] (when (= pid (:pid v)) k)) (:warm st)))]
        (if (nil? key)
          [:reply {:error :not-held} st]
          (do (try (sup/terminate-child! (:sup st) pid) (catch Exception _ nil))
              [:reply :destroyed
               (-> st
                   (update :busy dissoc pid)
                   (update :warm (fn [w] (into {} (remove (fn [[_ v]] (= pid (:pid v))) w)))))])))

      :hibernate
      (let [pid (second req)
            key (get-in st [:busy pid])]
        (if key
          (let [snap (str "snap-" (System/currentTimeMillis))]
            (gs/call! pid [:hibernate snap])
            [:reply snap (-> st (update :busy dissoc pid) (assoc-in [:snapshots snap] key))])
          [:reply {:error :not-held} st]))

      :restore
      (let [snap (second req)
            key (get-in st [:snapshots snap])]
        (if key
          (let [pid (sup/start-child! (:sup st) [key])]
            (sb/restore-snapshot! (sb/make-sandbox key) snap)
            [:reply pid (assoc-in st [:busy pid] key)])
          [:reply {:error :unknown-snapshot} st]))

      :stats
      [:reply {:warm (count (:warm st))
               :total (+ (count (:busy st)) (count (:warm st)))} st]

      [:reply {:error (str "unknown " (pr-str req))} st]))
  (terminate [_ _reason {:keys [sup]}]
    (when sup (try (sup/stop! sup) (catch Exception _ nil)))))

(defn start-pool [opts & {:as start-opts}]
  (gs/start (->SandboxPool opts) (merge {:trap true} start-opts)))

(def ^:private boot-timeout
  "How long a boot-path call may take before the caller times out. The VM
  boot (image seed + krun + DHCP lease + SSH) is slow — 30s+, well past
  ensemble's 5s default call timeout — so warm!/exec/restore/hibernate wait
  this long instead of surfacing a spurious :timeout."
  180000)

(defn acquire [pool boot-opts]
  (let [r (gs/call! pool [:acquire boot-opts] boot-timeout)]
    (when (and (map? r) (:error r)) (throw (ex-info "acquire" {:reason (:error r)})))
    r))

(defn release [pool pid]
  (let [r (gs/call! pool [:release pid] boot-timeout)]
    (when (and (map? r) (:error r)) (throw (ex-info "release" {:reason (:error r)})))
    r))

(defn destroy [pool pid]
  "Terminate the sandbox for a pid: its VM stops, its rootfs is released and its
  slot is pruned. Unlike release, which only warms the slot and leaves the guest
  holding its RAM. Returns :destroyed."
  (let [r (gs/call! pool [:destroy pid] boot-timeout)]
    (when (and (map? r) (:error r)) (throw (ex-info "destroy" {:reason (:error r)})))
    r))

(defn hibernate [pool pid]
  "Snapshot the sandbox's VM to disk and stop it; returns the snapshot-ref."
  (let [r (gs/call! pool [:hibernate pid] boot-timeout)]
    (when (and (map? r) (:error r)) (throw (ex-info "hibernate" {:reason (:error r)})))
    r))

(defn restore [pool snap]
  "Restore a snapshot-ref into a fresh warm sandbox; returns the pid."
  (let [r (gs/call! pool [:restore snap] boot-timeout)]
    (when (and (map? r) (:error r)) (throw (ex-info "restore" {:reason (:error r)})))
    r))

(defn stats [pool]
  (gs/call! pool [:stats] boot-timeout))

(defn close! [pool]
  "Stop the pool and its sandbox workers."
  (gs/stop! pool))

(defn exec [sandbox-pid cmd]
  (gs/call! sandbox-pid [:exec cmd] boot-timeout))

(defn warm [sandbox-pid]
  "Boot the sandbox's VM eagerly (the :warm handle-call)."
  (gs/call! sandbox-pid [:warm] boot-timeout))

(defn status [sandbox-pid]
  (gs/call! sandbox-pid [:status] boot-timeout))

(defn add-egress [sandbox-pid req]
  (gs/call! sandbox-pid [:add-egress req] boot-timeout))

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

;; -- chat drop-in -------------------------------------------------------------
;; A drop-in replacement for faraday.harness.exec/sandbox-exec-factory, so the
;; chat can ride the OTP tree instead of the hand-rolled pool. Fail-closed and
;; recycle-on-crash come from the supervisor (a crashed worker restarts; a
;; failed boot is a start error), so this is thinner than the hand-rolled one.

(def ^:private dump-guard-re
  #"(?:(?:^|[;&|]\s*)|(?:bash|sh)\s+(?:-lc|-c)\s+)(?:cat\s+\S|head\s+-n\s*[0-9]{4,}\s+\S)")

(defn- dump-guard
  "A guidance message when argv would dump a whole file, else nil."
  [argv]
  (let [cmd (str/join " " (map str argv))]
    (when (re-find dump-guard-re cmd)
      (str "Don't cat/head a whole file — it floods the context. Use the read_file tool (read_file {:path \"rel/path\"}; add :start/:end for a line range on a large file)."))))

(def ^:private argv-size-ceiling
  "Max total UTF-8 bytes an argv vector may carry before exec is refused
  (mirrors faraday.harness.exec/argv-size-ceiling). Keeps the spawn far from
  Linux ARG_MAX so a huge inline payload fails as guidance, not E2BIG."
  (* 128 1024))

(defn- argv-byte-size
  "Total UTF-8 byte length of an argv vector (the value handed to execve)."
  [argv]
  (reduce (fn [n arg] (+ n (alength (.getBytes ^String (str arg) "UTF-8")))) 0 argv))

(defn- oversized-argv-guard
  "Guidance message when an argv carries a huge inline payload (the E2BIG
  failure mode), else nil."
  [argv]
  (when (> (argv-byte-size argv) argv-size-ceiling)
    (str "argv is " (argv-byte-size argv) " bytes — over the safe " argv-size-ceiling
         "-byte ceiling; passing a huge string inline will fail exec with E2BIG "
         "(Argument list too long). Write the payload to /tmp first and pass it "
         "by reference (curl --data-binary @/tmp/out.txt).")))

(defn- argv-domain [argv]
  (some (fn [a]
          (let [s (str a)]
            (second (re-find #"(?:https?://|git@|ssh://)?([a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.[a-z]{2,})" s))))
        argv))

(defn- argv-port [argv]
  (let [joined (str/join " " (map str argv))
        explicit (second (re-find #":([0-9]{2,5})" joined))]
    (or explicit
        (cond (str/includes? joined "http://") 80
              (str/includes? joined "git://") 9418
              (str/includes? joined "ssh://") 22
              :else 443))))

(defn- argv->cmd [argv]
  (str/join " " (map (fn [s] (str "'" (str/replace (str s) "'" "'\\''") "'")) argv)))

(defn sandbox-exec-factory
  "Returns the same shape as faraday.harness.exec/sandbox-exec-factory:
  {:exec :warm! :close :pool-info :sandbox-status :add-egress!}, backed by the
  OTP pool + Sandbox workers. One held sandbox is reused across execs (matching
  the single-warm-VM chat)."
  [opts]
  ;; the OLD exec.clj defaulted these; keep them so the guest mounts the host
  ;; cwd at its own path and the sandbox home stays writable (the warm VM makes
  ;; ~/.faraday there).
  (let [opts (merge {:workspace-guest (:workspace opts)
                     :writable-home? true}
                    opts)
        state (atom {:pool nil :held nil :wanted nil})
        ensure-pool! (fn [] (or (:pool @state)
                                (let [p (start-pool opts)] (swap! state assoc :pool p) p)))
        ;; the boot opts the held sandbox was acquired against: the pool keys warm
        ;; slots by them, so a reconfigure (a new :memory-mib) is a new slot and a
        ;; new worker, and a later exec must not silently fall back to the old one
        held! (fn [] (or (:held @state)
                         (let [h (acquire (ensure-pool!) (or (:wanted @state) {}))]
                           (swap! state assoc :held h) h)))]
    {:exec (fn [name args]
             (cond
               (not (or (contains? #{"run_shell" "shell" "exec"} name)
                        (run-code-tool? name)))
               {:status :error :error (str "unknown tool " (pr-str name))}

               :else
               (let [argv (if (run-code-tool? name)
                            (:argv (run-code-argv name (:code args)
                                                        (or (:workspace opts) (System/getProperty "user.dir"))))
                            (:argv args))]
                 (cond
                   ;; UC1: mirror faraday.mycelium/cell-input->sandbox-request's
                   ;; argv invariant (non-empty vector of strings) inline —
                   ;; ensemble is a leaf module and cannot require the agent's
                   ;; mycelium namespace, so the one shared validator lives there
                   ;; and this is its faithful local shadow.
                   (not (and (vector? argv) (seq argv) (every? string? argv)))
                   {:status :error :error "tool args must be {:argv [..]} or {:code \"...\"}"}

                   (or (oversized-argv-guard argv) (dump-guard argv))
                   {:status :error :error (or (oversized-argv-guard argv) (dump-guard argv))}

                   :else
                   (try
                     (let [r (exec (held!) (argv->cmd argv))
                           res {:status (if (zero? (:exit r)) :ok :error)
                                :exit (:exit r) :stdout (:stdout r) :stderr (:stderr r)}]
                       (if (and (egress/egress-denied? r) (argv-domain argv))
                         (assoc res :kind :egress-denied :domain (argv-domain argv) :port (argv-port argv))
                         res))
                     (catch Exception e
                       {:status :error :error (str "sandbox exec failed: " (ex-message e))}))))))
     :warm! (fn [] (try (warm (held!)) nil (catch Exception e (str "sandbox boot failed: " (ex-message e)))))
     :close (fn [] (when-let [p (:pool @state)] (try (gs/stop! p) (catch Exception _ nil))))
     :pool-info (fn [] (try (status (held!)) (catch Exception _ {:warm? false})))
     :sandbox-status (fn [] (try (status (held!)) (catch Exception _ {:warm? false})))
     ;; libkrun sets RAM at boot and has no resize, hotplug or balloon, so a new
     ;; allocation means a new VM: terminate the held sandbox (stopping its guest
     ;; and freeing its RAM, which :release would leave held), acquire against the
     ;; pool with the new boot opts, and warm it. A failed re-boot leaves the
     ;; sandbox cold with the reason returned, never a silent host exec, and the
     ;; wanted opts are dropped so the next exec boots the pool default rather than
     ;; retrying a size the host refused.
     :reconfigure!
     (fn [overrides]
       (let [mem (:memory-mib overrides)]
         (cond
           (and (some? mem) (not (pos-int? mem)))
           {:ok false
            :error (str "memory-mib must be a positive whole number of MiB, got"
                        " " (pr-str mem))}

           :else
           (let [p (ensure-pool!)
                 held (:held @state)]
             (when held (try (destroy p held) (catch Exception _ nil)))
             (swap! state assoc :held nil :wanted overrides)
             (try
               (let [h (acquire p overrides)]
                 (swap! state assoc :held h)
                 (warm h)
                 {:ok true :memory-mib mem :status (status h)})
               (catch Exception e
                 (swap! state assoc :wanted nil)
                 {:ok false
                  :error (str "reconfigure failed, sandbox is cold: "
                              (ex-message e))}))))))
     :add-egress! (fn [req] (add-egress (held!) req))}))
