;; faraday-pool: warm VM pool + snapshot hibernate.
;;
;; DEPRECATED — being retired onto faraday.ensemble (the OTP re-expression).
;; The chat already runs its sandbox through faraday.ensemble (a Sandbox
;; gen_server over a :simple-one-for-one supervisor); the only remaining live
;; consumer of this module is faraday.harness.run (run-task! fan-out, which
;; needs hibernate/restore). Migration: port hibernate/restore onto
;; jolt.sandbox's save-snapshot!/restore-snapshot! (already on the sandbox),
;; then run.clj acquires/releases faraday.ensemble sandboxes and this module
;; is deleted. See the board task "retire faraday.pool onto faraday.ensemble".
;;
;; A pool keeps a bounded set of microVMs (jolt-microvm) keyed by image:
;; acquire reuses the most recently released warm VM for the image, boots one
;; while the live count is under :max-warm, and blocks until a release when
;; the pool is full; release evicts the least-recently-released VM past
;; :max-warm; hibernate/restore suspend and resume via snapshots. The Sandbox
;; Request is faraday-contracts SPEC.md §2; the pool owns VM lifecycle only:
;; running the request argv is the caller's job via (jolt.microvm/exec ...).
(ns faraday.pool
  "Warm VM pool and snapshot hibernate for a jolt-based control plane.

  The pool hands out warm microVMs (jolt-microvm) from jolt-oci images,
  reuses released ones (LRU across the warm set), and hibernates idle
  sandboxes to snapshots that can be restored later. A Sandbox Request is
  the faraday-contracts SPEC.md §2 shape. An optional admission hook (Budget
  Permit seam, SPEC.md §5) can gate acquire without a contract change.

  acquire/release/hibernate/restore/close! are concurrency-safe: a per-pool
  monitor serializes them, and acquire blocks while the pool holds :max-warm
  live VMs and nothing warm is available, so the pool never boots more than
  :max-warm live VMs. To run a request's argv, callers execute against the
  handle's live VM: (jolt.microvm/exec (:vm handle) ...)."
  (:require [jolt.sandbox :as sb]
            [clojure.java.shell :as shell]
            [faraday.contracts :as contracts])
  (:import [java.io File]))

(defrecord Pool [opts state lock])

;; An opaque sandbox handle: a warm jolt.sandbox (one VM) plus the metadata
;; the pool needs to release/hibernate it and to restore its snapshot. The
;; pool owns N sandboxes; each sandbox owns its one VM.
(defrecord Sandbox [id image sandbox boot-opts])

;; -- validation + ids --------------------------------------------------------

(defn- fail! [msg data]
  (throw (ex-info msg (assoc data :faraday.pool/error true))))

(defn- non-empty-string! [v field]
  (when-not (and (string? v) (seq v))
    (fail! (str (name field) " must be a non-empty string") {:field field :value v}))
  v)

(defn- next-id!
  "Allocate the next id for prefix (sb-/snap-) from the pool's monotonic
  id-seq. Returns \"prefix<n>\"."
  [state prefix]
  (let [s (swap! state update :id-seq inc)]
    (str prefix (:id-seq s))))

(defn- rm-rf!
  "Remove a path recursively if it exists."
  [path]
  (when (.exists (File. path))
    (let [r (shell/sh "rm" "-rf" "--" path)]
      (when-not (zero? (:exit r))
        (fail! "rm -rf failed" {:path path :stderr (:err r)}))))
  nil)

(defn- req-mount->microvm
  "Map a Sandbox Request mount {:host-path :tag :readonly} to a microvm mount
  {:host :guest :tag}, mounting at /mnt/<tag> unless a :guest is given."
  [m]
  (let [tag (:tag m)]
    (when-not (and tag (seq tag))
      (fail! "request mount requires a non-empty :tag" {:mount m}))
    {:host (:host-path m)
     :guest (or (:guest m) (str "/mnt/" tag))
     :tag tag}))

(defn- request->boot-opts
  "The jolt-microvm start! opts a Sandbox Request maps to, merged over the
  pool's defaults. :image comes from the request when present, else the pool."
  [pool request]
  (let [opts (:opts pool)
        bo {:image (or (:image request) (:image opts))
            :cache-dir (:cache-dir opts)
            :project-dir (or (:project-dir opts)
                             (System/getProperty "user.dir"))}
        bo (if (:arch opts) (assoc bo :arch (:arch opts)) bo)
        bo (if (:cpu request) (assoc bo :cpus (:cpu request)) bo)
        bo (if (:mem-mb request) (assoc bo :memory-mib (:mem-mb request)) bo)
        bo (if (seq (:mounts request))
             (assoc bo :mounts (mapv req-mount->microvm (:mounts request)))
             bo)]
    (non-empty-string! (:image bo) :image)
    bo))

;; -- warm-set helpers --------------------------------------------------------

(defn- warm-entry-for
  "The most recently released warm entry for image, or nil."
  [warm image]
  (let [cs (filter #(= image (:image %)) warm)]
    (when (seq cs) (apply max-key :stamp cs))))

(defn- lru-entry
  "The least recently released warm entry, or nil."
  [warm]
  (when (seq warm) (apply min-key :stamp warm)))

(defn- remove-warm
  "Drop the warm entry whose handle has id, keeping order."
  [warm id]
  (vec (remove #(= id (-> % :handle :id)) warm)))

(defn- live-handle?
  "True when handle is currently busy or warm in the pool."
  [pool handle]
  (let [s @(:state pool)
        id (:id handle)]
    (or (contains? (:busy s) id)
        (some #(= id (-> % :handle :id)) (:warm s)))))

(defn- boot-vm!
  "Boot a warm sandbox for boot-opts (slow; no state mutation). Callers reserve
  a boot slot under the pool monitor first, then call this OUTSIDE the monitor
  so concurrent acquires can boot in parallel. Returns a jolt.sandbox pool."
  [boot-opts]
  (let [p (sb/make-sandbox boot-opts)]
    (sb/warm! p)
    p))

(defn- evict-over!
  "While the warm set exceeds :max-warm, stop and drop the LRU warm VM.
  Callers hold the pool monitor."
  [pool]
  (let [state (:state pool)
        max-warm (:max-warm (:opts pool))]
    (loop []
      (when (> (count (:warm @state)) max-warm)
        (let [e (lru-entry (:warm @state))
              id (-> e :handle :id)]
          (try (sb/close! (:sandbox (:handle e))) (catch Exception _ nil))
          (swap! state (fn [s] (-> s
                                   (assoc :warm (remove-warm (:warm s) id))
                                   (update :total dec))))
          (recur))))))

;; -- public API --------------------------------------------------------------

(defn new-pool
  "Open (or create) a pool rooted at opts. Required: :image (OCI ref),
  :cache-dir. Optional: :max-warm (int, the bound on live VMs),
  :admission-hook (fn request -> truthy to proceed, nil = always admit).
  Returns an opaque pool handle."
  [opts]
  (let [opts (or opts {})
        image (non-empty-string! (:image opts) :image)
        cache-dir (non-empty-string! (:cache-dir opts) :cache-dir)
        max-warm (or (:max-warm opts) 4)]
    (when-not (and (integer? max-warm) (not (neg? max-warm)))
      (fail! ":max-warm must be a non-negative integer" {:max-warm max-warm}))
    (.mkdirs (File. cache-dir))
    (->Pool (assoc opts :image image :cache-dir cache-dir :max-warm max-warm)
            (atom {:warm [] :busy {} :total 0 :booting 0 :snapshots {} :id-seq 0 :stamp 0})
            (Object.))))

(defn acquire
  "Hand out a sandbox for request (a Sandbox Request map, SPEC.md §2). Reuses
  a warm VM for the image when one is available, boots one while fewer than
  :max-warm VMs are live, and blocks until a release when the pool is full.
  If the pool has an admission hook and it returns falsy, throws
  :admission-denied. Returns an opaque sandbox handle."
  [pool request]
  (let [opts (:opts pool)
        hook (:admission-hook opts)]
    (when-not (map? request)
      (fail! "request must be a map" {:request request}))
    (let [request (contracts/decode! :sandbox-request
                     (merge request
                            (when-not (contains? request :v) {:v 1})
                            (when-not (contains? request :request-id)
                              {:request-id (str "req_" (java.util.UUID/randomUUID))})
                            (when-not (contains? request :image) {:image (:image opts)})))
          boot-opts (request->boot-opts pool request)
          image (:image boot-opts)
          state (:state pool)
          lock (:lock pool)
          max-warm (:max-warm opts)]
      (when (and hook (not (hook request)))
        (fail! "admission denied" {:type :admission-denied :request-id (:request-id request)}))
      (loop []
        (let [reservation
              (locking lock
                (let [s @state
                      e (warm-entry-for (:warm s) image)]
                  (cond
                    e (let [h (:handle e)]
                        (swap! state (fn [s] (-> s
                                                 (assoc :warm (remove-warm (:warm s) (:id h)))
                                                 (assoc-in [:busy (:id h)] h))))
                        [:handle h])
                    (< (+ (:total s) (or (:booting s) 0)) max-warm)
                    (let [id (next-id! state "sb-")]
                      (swap! state update :booting inc)
                      [:boot id boot-opts])
                    :else
                    (do (try (.wait lock)
                             (catch InterruptedException e
                               (.interrupt (Thread/currentThread))
                               (throw (RuntimeException. "interrupted acquiring sandbox" e))))
                        [:retry]))))]
          (case (first reservation)
            :handle (second reservation)
            :boot (let [[_ id bo] reservation]
                    (try
                      (let [sandbox (boot-vm! bo)  ; slow; outside the monitor
                            h (->Sandbox id image sandbox bo)]
                        (locking lock
                          (swap! state (fn [s] (-> s (update :total inc)
                                                   (update :booting dec)
                                                   (assoc-in [:busy id] h))))
                          (.notifyAll lock))
                        h)
                      (catch Exception e
                        (locking lock
                          (swap! state update :booting dec)
                          (.notifyAll lock))
                        (throw e))))
            :retry (recur)))))))

(defn release
  "Return handle to the warm pool, or discard it if the pool is full. Wakes
  waiters blocked in acquire. Returns the pool's new warm count."
  [pool handle]
  (let [state (:state pool)
        lock (:lock pool)
        id (:id handle)]
    (locking lock
      (when-not (live-handle? pool handle)
        (fail! "handle is not held by this pool" {:id id}))
      (swap! state (fn [s]
                     (let [s (if (contains? (:busy s) id)
                               (update s :busy dissoc id)
                               (assoc s :warm (remove-warm (:warm s) id)))
                           s (update s :stamp inc)]
                       (update s :warm (fn [w] (conj (vec w)
                                                     {:stamp (:stamp s)
                                                      :image (:image handle)
                                                      :handle handle}))))))
      (evict-over! pool)
      (.notifyAll lock)
      (count (:warm @state)))))

(defn hibernate
  "Suspend handle to a snapshot and return its snapshot-ref (opaque string)."
  [pool handle]
  (let [state (:state pool)
        lock (:lock pool)
        id (:id handle)]
    (locking lock
      (when-not (live-handle? pool handle)
        (fail! "handle is not held by this pool" {:id id}))
      (let [snap-ref (next-id! state "snap-")
            sandbox (:sandbox handle)]
        (sb/save-snapshot! sandbox snap-ref)
        (try (sb/close! sandbox) (catch Exception _ nil))
        (swap! state (fn [s]
                       (let [s (if (contains? (:busy s) id)
                                 (update s :busy dissoc id)
                                 (assoc s :warm (remove-warm (:warm s) id)))]
                         (-> s
                             (update :total dec)
                             (assoc-in [:snapshots snap-ref] {:image (:image handle)
                                                              :boot-opts (:boot-opts handle)})))))
        snap-ref))))

(defn restore
  "Resume snapshot-ref into a warm sandbox and return its handle."
  [pool snapshot-ref]
  (let [state (:state pool)
        lock (:lock pool)]
    (locking lock
      (let [meta (get-in @state [:snapshots snapshot-ref])]
        (when-not meta
          (fail! "snapshot-ref is not held by this pool" {:snapshot-ref snapshot-ref}))
        (let [{:keys [image boot-opts]} meta
              _ (sb/restore-snapshot! (sb/make-sandbox boot-opts) snapshot-ref)
              sandbox (boot-vm! boot-opts)
              h (->Sandbox (next-id! state "sb-") image sandbox boot-opts)]
          (swap! state (fn [s]
                         (let [s (-> s (update :total inc) (update :stamp inc))]
                           (update s :warm (fn [w] (conj (vec w)
                                                         {:stamp (:stamp s)
                                                          :image image
                                                          :handle h}))))))
          h)))))

(defn stats
  "Return {:warm n, :total n, :snapshots n} for the pool."
  [pool]
  (let [s @(:state pool)]
    {:warm (count (:warm s)) :total (:total s) :snapshots (count (:snapshots s))}))

(defn close!
  "Shut down every sandbox and close the pool."
  [pool]
  (let [state (:state pool)
        lock (:lock pool)]
    (locking lock
      (let [s @state]
        (doseq [e (:warm s)]
          (try (sb/close! (:sandbox (:handle e))) (catch Exception _ nil)))
        (doseq [h (vals (:busy s))]
          (try (sb/close! (:sandbox h)) (catch Exception _ nil)))
        (rm-rf! (str (:cache-dir (:opts pool)) "/snapshots"))
        (reset! state {:warm [] :busy {} :total 0 :booting 0 :snapshots {} :id-seq 0 :stamp 0})
        :closed))))
