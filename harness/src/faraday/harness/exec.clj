;; faraday.harness.exec - the chat's tool executors, pulled out of
;; faraday.harness.chat (Edit 4 chat half, de-composition): the default host
;; executor and the jolt-sandbox warm-VM executor. Both sit behind the chat's
;; :exec seam, poll turn/*interrupt* to stop a command mid-flight, and report
;; live stdout through turn/*on-eval*. host-exec runs argv on the host in
;; faraday's cwd (or a run_<lang> :code via a scratch file); sandbox-exec-factory
;; builds a stateful executor over jolt.sandbox that FAILS CLOSED (no host
;; fallback). The pure helpers (dump-guard, argv->cmd, group-members,
;; kvm-preflight) travel with the executors they serve.
(ns faraday.harness.exec
  (:require [clojure.string :as str]
            [faraday.harness :as h]
            [faraday.harness.tools :as tools]
            [faraday.harness.turn :as turn]))

(def ^:private dump-guard-re
  #"(?:(?:^|[;&|]\s*)|(?:bash|sh)\s+(?:-lc|-c)\s+)(?:cat\s+\S|head\s+-n\s*[0-9]{4,}\s+\S)")

(defn- dump-guard
  "A guidance message when argv would dump a whole file, else nil. Lives at the
  exec seam so a `cat file` never floods the model context: the model is told to
  re-read surgically instead of being allowed the dump."
  [argv]
  (let [cmd (str/join " " (map str argv))]
    (when (re-find dump-guard-re cmd)
      (str "Don't cat/head a whole file — it floods the context. Use the read_file tool (read_file {:path \"rel/path\"}; add :start/:end for a line range on a large file)."))))

(defn host-exec
  "The default tool executor: run argv on the host in faraday's cwd, or evaluate
  a run_<lang> tool's :code via a scratch file. Returns
  {:status :ok|:error :exit int|nil :stdout :stderr :error}. The :exec seam lets
  a sandbox (jolt-sandbox microVM with volume mounts) take this slot instead."
  [name args]
  (let [argv (if (tools/run-code-tool? name)
               (:argv (tools/run-code-argv name (:code args) (System/getProperty "user.dir")))
               (:argv args))]
    (cond
      (not (and (vector? argv) (seq argv)))
      {:status :error :error "tool args must be {:argv [..]}, or {:code \"...\"} for a run_* tool"}

      (not (or (contains? #{"run_shell" "shell" "exec"} name)
               (tools/run-code-tool? name)))
      {:status :error :error (str "unknown tool " (pr-str name))}

      :else
      (if-let [guard (dump-guard argv)]
        {:status :error :error guard}
        (let [r (h/run-command-streaming argv 120000 turn/*on-eval* :interrupt turn/*interrupt*)]
        (cond
          (:interrupted? r)
          {:status :error :error "interrupted" :interrupted? true :stdout (:out r)}

          (or (:timeout? r) (nil? (:exit r)))
          {:status :error :error "timed out" :stdout (:out r)}

          :else
          {:status (if (zero? (:exit r)) :ok :error)
           :exit (:exit r)
           :stdout (:out r)
           :stderr ""}))))))

(defn- argv->cmd
  "Single-quote each argv element for the guest sh."
  [argv]
  (str/join " " (map (fn [s] (str "'" (str/replace (str s) "'" "'\\''") "'")) argv)))

(defn group-members
  "Members of `group` parsed from /etc/group-style lines. Returns a set of names,
  or nil when the group line is absent."
  [lines group]
  (let [line (some (fn [l]
                     (let [l (str/trim l)]
                       (when (str/starts-with? l (str group ":")) l)))
                   lines)]
    (when line
      (set (remove str/blank?
                   (str/split (or (last (str/split line #":" -1)) "") #","))))))

(defn kvm-preflight
  "Describe the host's /dev/kvm for the sandbox: {:exists? :writable? :member?}.
  :member? says whether the current user is listed in the kvm group, so the
  advice differs (re-login vs usermod)."
  []
  (let [kvm (java.io.File. "/dev/kvm")
        user (System/getProperty "user.name")
        members (try
                  (group-members (str/split-lines (slurp "/etc/group")) "kvm")
                  (catch Exception _ nil))]
    {:exists? (.exists kvm)
     :writable? (and (.exists kvm) (.canWrite kvm))
     :member? (boolean (and members (members user)))}))

(defn sandbox-preflight!
  "HARD gate: sandbox selected but this process can't open /dev/kvm -> exit 1
  with a copy-pasteable fix. `faraday chat --exec shell` bypasses this."
  []
  (let [{:keys [exists? writable? member?]} (kvm-preflight)]
    (when (not writable?)
      (binding [*out* *err*]
        (println "⚠ faraday: /dev/kvm" (if exists? "not writable" "missing")
                 "— the sandbox will fail closed.")
        (if member?
          (do (println "   you're in the kvm group, but this shell predates it.")
              (println "   fix:  sg kvm -c \"faraday chat ...\"    (or log out and back in)"))
          (do (println "   you're not in the kvm group.")
              (println "   fix:  sudo usermod -aG kvm $USER    (then log out and back in)")))
        (System/exit 1)))))

(def ^:private network-fail-re
  #"(?i)(connection (timed out|refused)|could not resolve|network (is )?unreachable|no route to host|temporary failure in name resolution|name or service not known|getaddrinfo|resolve host)")

(defn- argv-domain
  "First hostname-looking token in an argv (URL, git@, or bare host)."
  [argv]
  (some (fn [a]
          (let [s (str a)]
            (second (re-find #"(?:https?://|git@|ssh://)?([a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.[a-z]{2,})" s))))
        argv))

(defn- argv-port
  "First explicit :<port> in an argv, else infer from the scheme, else 443."
  [argv]
  (let [joined (str/join " " (map str argv))
        explicit (second (re-find #":([0-9]{2,5})" joined))]
    (or explicit
        (cond (str/includes? joined "http://") 80
              (str/includes? joined "git://") 9418
              (str/includes? joined "ssh://") 22
              :else 443))))

(defn- egress-denied?
  "True when a sandbox exec result looks like a network failure (the default-deny
  egress dropped or sinkholed the request), distinct from an ordinary command
  error."
  [r]
  (and (not (zero? (:exit r)))
       (re-find network-fail-re (str (:stdout r) " " (:stderr r)))))

(defn sandbox-exec-factory
  "Build a stateful tool executor over jolt.sandbox: a warm alpine microVM with
  the operator's cwd volume-mounted at its own absolute path (workspace-guest =
  the host cwd, so host paths work inside). The pool boots lazily on the
  first tool call and is reused; (close) stops it. Returns {:exec (fn [name
  args] -> result) :close (fn [])}. Tool calls FAIL CLOSED: if the sandbox cannot
  boot, the call returns {:status :error :error ..} and every later call returns
  the same error — there is no host-exec fallback. opts: :workspace (host dir at
  /workspace), :mounts (extra host-dir->guest-dir virtiofs mounts, same shapes
  jolt.microvm/start! takes: {host guest} map, [{:host :guest :tag}] specs, or
  [[host guest] ..] pairs), :project-dir (dir whose deps.edn provides the
  sandbox stack), :cache-dir, :image (default alpine:3.20), :nix-flake (flake
  devShell ref layered into the VM, e.g. \".#default\")."
  [opts]
  (let [state (atom {:pool nil :failed? false :boot-error nil})
        sb-make-pool (requiring-resolve 'jolt.sandbox/make-pool)
        sb-pool-exec (requiring-resolve 'jolt.sandbox/pool-exec)
        sb-close-pool! (requiring-resolve 'jolt.sandbox/close-pool!)
        sb-pool-add-egress! (requiring-resolve 'jolt.sandbox/pool-add-egress!)
        sb-pool-warm! (requiring-resolve 'jolt.sandbox/pool-warm!)
        sb-pool-info (requiring-resolve 'jolt.sandbox/pool-info)
        workspace (or (:workspace opts) (System/getProperty "user.dir"))
        mounts (:mounts opts)
        project-dir (or (:project-dir opts)
                      (System/getenv "FARADAY_HARNESS_DIR")
                      (System/getProperty "user.dir"))
        cache-dir (or (:cache-dir opts)
                      (str (System/getProperty "user.home") "/.cache/jolt-microvm"))
        image (or (:image opts) "alpine:3.20")
        packages (:packages opts)
        nix-flake (:nix-flake opts)
        egress (:egress opts)
        ensure-pool! (fn []
                       (or (:pool @state)
                           (let [p (sb-make-pool {:image image
                                                  :cache-dir cache-dir
                                                  :project-dir project-dir
                                                  :workspace workspace
                                                  :workspace-guest workspace
                                                  :mounts mounts
                                                  :writable-home? true
                                                  :packages packages
                                                  :nix-flake nix-flake
                                                  :egress egress})]
                             (swap! state assoc :pool p)
                             p)))
        recycle-pool! (fn []
                        (when-let [p (:pool @state)]
                          (try (sb-close-pool! p) (catch Exception _ nil))
                          (swap! state dissoc :pool)))]
    {:exec (fn [name args]
             (cond
               (not (or (contains? #{"run_shell" "shell" "exec"} name)
                        (tools/run-code-tool? name)))
               {:status :error :error (str "unknown tool " (pr-str name))}

               (:failed? @state)
               {:status :error :error (:boot-error @state) :fatal? true}

               :else
               (let [argv (if (tools/run-code-tool? name)
                            (:argv (tools/run-code-argv name (:code args) workspace))
                            (:argv args))]
                 (if (not (and (vector? argv) (seq argv)))
                   {:status :error :error "tool args must be {:argv [..]}, or {:code \"...\"} for a run_* tool"}
                   (if-let [guard (dump-guard argv)]
                     {:status :error :error guard}
                     (try
                       (let [p (ensure-pool!)
                           r (sb-pool-exec p (argv->cmd argv) :timeout-ms 120000 :cwd workspace :interrupt turn/*interrupt*)]
                       (if (:interrupted? r)
                         {:status :error :error "interrupted" :interrupted? true}
                         (if (and (contains? #{126 127 255} (:exit r))
                                  (str/blank? (str (:stdout r)))
                                  (str/blank? (str (:stderr r))))
                           ;; 255 = ssh transport failure; 126/127 with empty
                           ;; output = the devShell layer dropped (nix-store
                           ;; binaries gone). Either way the VM is unusable:
                           ;; drop it so the next call boots fresh.
                           (do (recycle-pool!)
                               {:status :error
                                :error "sandbox VM unreachable (recycled); retry"
                                :fatal? false
                                :retryable? true})
                           (let [res {:status (if (zero? (:exit r)) :ok :error)
                                      :exit (:exit r)
                                      :stdout (:stdout r)
                                      :stderr (:stderr r)}]
                             (if (and (egress-denied? r) (argv-domain argv))
                               (assoc res :kind :egress-denied
                                      :domain (argv-domain argv)
                                      :port (argv-port argv))
                               res)))))
                     (catch Exception e
                       (let [msg (str "sandbox exec failed (" (or (ex-message e) "?") ")")
                             boot? (nil? (:pool @state))]
                         (if boot?
                           (swap! state assoc :failed? true :boot-error msg)
                           (recycle-pool!))
                         {:status :error :error msg :fatal? boot?}))))))))
     :warm! (fn []
              ;; boot the pool eagerly so faraday starts with a warm VM instead
              ;; of paying the boot (and any boot failure) on the first tool
              ;; call. Returns nil on success, else the error string.
              (try
                (sb-pool-warm! (ensure-pool!))
                nil
                (catch Exception e
                  (let [msg (str "sandbox boot failed (" (or (ex-message e) "?") ")")]
                    (swap! state assoc :failed? true :boot-error msg)
                    msg))))
     :pool-info (fn []
                  (when-let [p (:pool @state)] (sb-pool-info p)))
     :sandbox-status (fn []
                       ;; the agent-facing view: warm/cold + ip/tap + the live
                       ;; egress allow-list, so the model sees the sandbox state
                       ;; directly instead of reaching for the unrelated vm-pool
                       ;; pool_stats/vm_start tools.
                       (when-let [p (:pool @state)]
                         (let [info (sb-pool-info p)
                               vm (:vm @(:state p))]
                           (assoc info :egress (when vm @(:egress vm))))))
     :close (fn []
              (when-let [p (:pool @state)]
                (try (sb-close-pool! p) (catch Exception _ nil))))
     :add-egress! (fn [req]
                    ;; live-edit the tapmasq allow-list behind a HITL 'allow'
                    (when-let [p (:pool @state)]
                      (sb-pool-add-egress! p {:domain (:domain req) :port (:port req)})))}))

