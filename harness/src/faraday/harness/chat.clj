;; faraday.harness.chat — the chat CLI: flag/mount parsing, sandbox + session
;; setup, and the cmd-chat entry point. It builds the opts map and hands it to
;; faraday.harness.console, which mounts faraday.harness.app/chat-app. The
;; component and all its helpers live in faraday.harness.app.
(ns faraday.harness.chat
  (:require [clojure.string :as str]
            [faraday.harness :as h]
            [faraday.harness.bootstrap :as bootstrap]
            [faraday.harness.boot-heal :as boot-heal]
            [faraday.harness.config :as config]
            [faraday.calculus.clamp :as clamp]
            [faraday.harness.exec :as exec]
            [faraday.ensemble :as ensemble]
            [faraday.harness.log]
            [faraday.harness.worker :as worker]
            [otel.sdk :as sdk]
            [otel.exporter.stdout :as stdout]
            [otel.trace :as trace]
            [faraday.harness.session :as session]
            [faraday.harness.flake :as flake]
            [faraday.harness.tools :as tools]
            [faraday.harness.skill :as skill]
            [faraday.webfetch :as wf]
            [faraday.harness.cells :as cells]
            [faraday.cells.loader :as cell-loader]
            [faraday.harness.mycelium-cells :as mc]
            [faraday.harness.loop :as loop]
            [faraday.harness.image :as image]
            [faraday.harness.llm :as llm]
            [faraday.harness.models :as models]
            [faraday.harness.self :as self]
            [faraday.harness.recall :as recall]
            [faraday.harness.sandbox-memory :as smem]
            [jolt.host :as host]
            [glimmer-tui.core :as tui]))

(defn- chat-flags
  "--key v | --key=v -> {key v} for chat's small flag set."
  [args]
  (loop [as (seq args) m {}]
    (if-not as
      m
      (let [a (first as)]
        (if (str/starts-with? a "--")
          (let [[k v] (str/split (subs a 2) #"=" 2)]
            (if v
              (recur (next as) (assoc m (keyword k) v))
              (recur (nnext as) (assoc m (keyword k) (second as)))))
          (if (= "-c" a)
            (recur (next as) (assoc m :c "true"))
            (recur (next as) m)))))))

(defn- default-mounts
  "Host dirs the operator's config lives in, mounted read-only at the sandbox
  user's matching guest home paths (/home/sandbox is writable in this sandbox),
  so faraday (or a tool) inside the exec can READ the same ~/.faraday/
  settings.json and ~/.nodecode/auth.json as the host without writing them."
  []
  (let [home (System/getProperty "user.home")]
    (vec
     (for [[h g] [[(str home "/.faraday") "/home/sandbox/.faraday"]
                  [(str home "/.nodecode") "/home/sandbox/.nodecode"]]
           :when (.isDirectory (java.io.File. h))]
       {:host h :guest g :readonly? true}))))

(defn- mount-flags
  "Parse repeatable --mount host:guest[:ro|rw] (or --mount=...) into a vector
  of {:host :guest :readonly?}; explicit flags override defaults/settings."
  [args]
  (loop [as (seq args) acc []]
    (if-not as
      acc
      (let [a (first as)]
        (cond
          (str/starts-with? a "--mount=")
          (let [spec (config/parse-mount (subs a (count "--mount=")))]
            (recur (next as) (cond-> acc spec (conj spec))))

          (= a "--mount")
          (let [spec (some-> (second as) config/parse-mount)]
            (recur (nnext as) (cond-> acc spec (conj spec))))

          :else
          (recur (next as) acc))))))

(defn- merge-mounts
  "Merge mount-spec collections by host path; later collections win."
  [& colls]
  (vec (vals (reduce (fn [m coll]
                       (reduce (fn [mm spec] (assoc mm (:host spec) spec)) m coll))
                     {}
                     colls))))

(defn- snapshot-tool
  "snapshot: dump the session's durable transcript + salient facts to a portable
  jolt image. The durable state is the last completed turn's checkpoint (this
  turn's entries persist only after it ends). Returns the run_shell shape."
  [stores thread-id]
  (if (and stores thread-id (:dir stores))
    (if-let [p (image/snapshot! (:dir stores)
                                {:thread-id thread-id
                                 :messages (session/resume stores thread-id)
                                 :salient (session/salient stores thread-id)})]
      {:status :ok :exit 0 :stdout (str "snapshot saved " p) :stderr ""}
      {:status :error :exit 1 :stdout "" :stderr "snapshot failed" :error "snapshot failed"})
    {:status :error :exit 1 :stdout "" :stderr "no session store" :error "no session store"}))

(defn- restore-tool
  "restore: read a jolt image back as this session's transcript. Returns the
  run_shell shape."
  [stores thread-id args]
  (let [path (or (not-empty (str (:path args))) (str (:dir stores) "/snapshot.jimg"))]
    (if (and stores thread-id (.isFile (java.io.File. path)))
      (try
        (let [v (image/restore! path)
              msgs (or (:messages v) (when (vector? v) v) [])]
          (session/checkpoint! stores thread-id msgs)
          {:status :ok :exit 0 :stdout (str "restored " (count msgs) " messages from " path) :stderr ""})
        (catch Exception e
          {:status :error :exit 1 :stdout ""
           :stderr (str "restore failed: " (or (ex-message e) "?"))
           :error (str (or (ex-message e) "?"))}))
      {:status :error :exit 1 :stdout ""
       :stderr (str "no snapshot at " path)
       :error (str "no snapshot at " path)})))

(def ^:private otel-log (str (System/getProperty "user.home") "/.cache/faraday/otel.log"))

;; init the OTel SDK for its side effect (the exporter writes to otel-log); the
;; binding is unused — `tracer` below is what spans reference.
(sdk/init! {:service-name "faraday-harness"
            :processor :simple
            :exporter (stdout/json-exporter {:writer (fn [s] (spit otel-log (str s "\n") :append true))})})
(def ^:private tracer (sdk/tracer "faraday.harness"))

(defn project-db?
  "Whether a .faraday/harness.db stands in dir or any ancestor of it — the
  question setup-chat asks before auto-initializing a fresh directory. False
  when the walk reaches the filesystem root without finding one."
  [dir]
  (loop [d (.getCanonicalFile (java.io.File. dir))]
    (let [db (java.io.File. (java.io.File. d ".faraday") "harness.db")]
      (cond
        (.isFile db) true
        (nil? (.getParentFile d)) false
        :else (recur (.getParentFile d))))))

(defn ensure-project!
  "Initialize root in place when no .faraday/harness.db stands in it or any
  ancestor — a subdirectory of an initialized project still walks up to its
  root and is left alone. A no-op then, the whole init sequence otherwise
  (see faraday.harness.main/init-project!). setup-chat calls this before the
  project lookup, so the first `faraday chat` in a fresh directory works the
  way `faraday init` followed by `faraday chat` would, without the operator
  having to know the incantation."
  [root]
  (when-not (project-db? root)
    ((requiring-resolve 'faraday.harness.main/init-project!) root)
    (binding [*out* *err*]
      (println "faraday: no project here — initialized" root)))
  root)

(defn setup-chat
  "Build the chat opts + cleanup handles from flags. Returns {:opts :thread-id
  :close}. faraday.harness.console embeds these same opts in the chat mode, so
  this is the single place the chat's sandbox/tools/session are wired."
  [args]
  (let [flags (chat-flags args)
        exec-mode (or (:exec flags) "sandbox")
        _ (when (= "sandbox" exec-mode) (exec/sandbox-preflight!))
        ;; the cell loader: the store's enabled cells' :provides register into
        ;; the runtime here — the one place the chat's tools are wired. A cell
        ;; that fails to load degrades inside boot-load! (logged + skipped);
        ;; this catch keeps even a store-read failure from crashing boot.
        _ (try (cell-loader/boot-load!)
               (catch Exception e
                 (binding [*out* *err*]
                   (println "⚠ faraday: cell loader —" (ex-message e)))))
        full-cfg (config/load-config {})
        _ (tools/set-tool-result-limit! (:tool-result-limit full-cfg))
        sandbox-cfg (config/resolve-sandbox full-cfg)
        mounts (merge-mounts (default-mounts)
                             (config/resolve-mounts full-cfg)
                             (mount-flags args))
        root (.getCanonicalPath (java.io.File. (System/getProperty "user.dir")))
        _ (ensure-project! root)
        proj-root (tools/find-root root)
        ;; the mycelium cell registry: cells persisted under
        ;; .faraday/mycelium-cells re-register here, so every session's workflow
        ;; manifests resolve their :cells. A cell whose body no longer resolves
        ;; is skipped (logged) — boot never crashes over a cell.
        _ (try (let [r (mc/reload-persisted! proj-root println)]
                 (when (seq (:loaded r))
                   (binding [*out* *err*]
                     (println "faraday: mycelium cells:"
                              (str/join ", " (map str (:loaded r)))))))
               (catch Exception e
                 (binding [*out* *err*]
                   (println "⚠ faraday: mycelium cells —" (ex-message e)))))
        stores (delay (try (session/open root) (catch Exception _ nil)))
        thread-id (if-let [given (:thread flags)]
                    (do
                      (when-not @stores
                        (throw (ex-info "could not open the session store to resume a thread" {})))
                      (or (session/resolve-thread @stores given)
                          (throw (ex-info (str "no session matches thread id " (pr-str given)
                                               "; pass the full id (printed on exit) or its trailing short form")
                                          {}))))
                    (or (when (or (:c flags) (:continue flags))
                          ;; -c / --continue: open the newest session begun in
                          ;; this folder without asking — nodecode's -c.
                          (when-let [ss (seq (session/list-sessions @stores))]
                            (:id (last ss))))
                        (session/default-thread-id)))
        ;; the TUI's boot indicator: the sandbox warm runs in the background and
        ;; streams its stages into this atom (faraday.harness.app reads
        ;; :boot-state out of the chat opts). nil when there is no VM to warm,
        ;; so the indicator settles straight to "● ready".
        boot-state (atom (when (= "sandbox" exec-mode) {}))
        sandbox (when (= "sandbox" exec-mode)
                  (trace/with-span [_sp worker/tracer "sandbox.boot" {}]
                  (ensemble/sandbox-exec-factory {:workspace (System/getProperty "user.dir")
                                         :mounts mounts
                                         :packages (:apk-packages sandbox-cfg)
                                         ;; a relative ref (.#default) names the flake in the
                                         ;; directory it is resolved against, and that directory is
                                         ;; the workspace above — the operator's cwd. Point it at a
                                         ;; flake that exists, or a chat started outside a project
                                         ;; fails at warm before the VM ever boots.
                                         :nix-flake (flake/absolute-flake-ref (:nix-flake sandbox-cfg)
                                                                              (System/getProperty "user.dir")
                                                                              (flake/repo-root))
                                         :egress (:egress sandbox-cfg)
                                         ;; the guest's libkrun allocation. Both are
                                         ;; boot-time settings, so nil means
                                         ;; jolt-microvm's 512 MiB default and a
                                         ;; change re-boots the VM.
                                         :memory-mib (:memory-mib sandbox-cfg)
                                         :cpus (:cpus sandbox-cfg)
                                         ;; the boot stages stream into the TUI's
                                         ;; boot indicator (:boot-state), never to
                                         ;; the terminal: a slow/failed warm is
                                         ;; visible in the chat surface, not a
                                         ;; silent hang and not shell noise
                                         :on-progress (fn [stage]
                                                        (swap! boot-state assoc
                                                               :stage (name stage)
                                                               :error nil))})))
        ;; capture the guest serial console + libkrun logs so a failed boot is
        ;; visible in ~/.cache/faraday/boot.log, not a silent hang. Ensure the
        ;; dir exists first: the runner redirects its output to this path and
        ;; Java's ProcessBuilder will not create the parent.
        boot-log (when sandbox (boot-heal/ensure-boot-log-dir!))
        _ (when boot-log (host/setenv! "JOLT_RUNNER_LOG" boot-log))
        ;; the warm itself is deferred to the TUI (faraday.harness.app): the
        ;; boot sequence is rendered there as it happens instead of printed here
        ;; before the alternate screen exists.
        warm! (when sandbox (:warm! sandbox))
        ;; warm in the background so the TUI owns the screen: the boot stages
        ;; stream into :boot-state and the status line cycles "○ <stage>" until
        ;; the guest is up, then settles to "● ready". A failed warm surfaces
        ;; its cause in the same indicator instead of exiting the process.
        _ (when warm!
            (future
              (try
                (when-let [err (warm!)]
                  (swap! boot-state assoc :error (str err)
                         :tail (boot-heal/boot-log-tail boot-log 40)))
                (finally
                  (swap! boot-state assoc :done? true)))))
        sandbox-ctx (when sandbox
                      (str "Tools run in a jolt-sandbox microVM (alpine); the workspace is mounted at its own host path, so host paths work inside"
                           (when (:nix-flake sandbox-cfg)
                             (str "; the nix devShell " (:nix-flake sandbox-cfg) " is layered in (PATH + env vars)"))
                           (when (seq mounts)
                             (str "; mounts: "
                                  (str/join ", " (map (fn [m] (str (:host m) " -> " (:guest m))) mounts))))
                           ;; the agent must see the sandbox pool state, not the
                           ;; unrelated vm-pool: name it warm/cold + the egress
                           ;; allow-list so it checks sandbox_status instead of
                           ;; re-trying vm_start/pool_stats.
                           (let [st ((:sandbox-status sandbox))]
                             (str "; sandbox VM is " (if (:warm? st) "warm (ready)" "cold")
                                  ;; the agent must know the guest's RAM and that
                                  ;; there is a knob for it: its own discovery pass
                                  ;; concluded there was none
                                  (str "; " (smem/describe sandbox-cfg))
                                  "; egress allow-domains " (pr-str (get-in st [:egress :allow-domains]))
                                  "; egress allow-ports " (pr-str (get-in st [:egress :allow-ports]))
                                  ". Check it with sandbox_status — vm_start/pool_stats are a SEPARATE task-run pool, not this sandbox."))))
        shell-exec (if sandbox (:exec sandbox) exec/host-exec)
        hd (delay (try (tools/open proj-root) (catch Exception _ nil)))
        board (when (and (.isFile (java.io.File. (str proj-root "/.faraday/harness.db")))
                         @hd)
                (try (h/project-by-root @hd proj-root) (catch Exception _ nil)))
        board-ready? (boolean board)
        _ (when board
            (try
              (when-let [rs (some #(when (= 1 (:is_root %)) %) (h/scope-list @hd (:id board)))]
                (doseq [hk (cell-loader/cell-hooks)]
                  (h/hook-add! @hd (assoc hk :project-id (:id board) :scope-id (:id rs)))))
              (catch Exception _ nil)))
        active-tasks (when board
                       (try
                         (let [ts (h/task-list @hd (:id board))
                               active (filter #(contains? #{"open" "in_progress" "blocked"} (:status %)) ts)]
                           (not-empty
                            (mapv (fn [t]
                                    (let [title (str (:title t))]
                                      (str (:id t) " [" (:priority t) "][" (:status t) "] "
                                           (subs title 0 (min 80 (count title))))))
                                  (take 8 active))))
                         (catch Exception _ nil)))
        boot-context (bootstrap/boot-context-lines
                      {:cwd root
                       :proj-root proj-root
                       :board-ready? board-ready?
                       :project-desc (or (bootstrap/readme-desc root) (bootstrap/top-level-summary root))
                       :git-summary (bootstrap/git-summary root)
                       :recent-commits (bootstrap/recent-commits root)
                       :tasks active-tasks})
        pool-ref (atom nil)
        cells-mem (fn [] (some-> @stores :memory))
        _ (when-let [mem (cells-mem)] (cells/migrate! proj-root mem))
        exec (fn [name args]
               (cond
                 (or (contains? #{"run_shell" "shell" "exec"} name)
                     (tools/run-code-tool? name))
                 (shell-exec name args)

                 (= "cells" name) (cells/list-tool (cells-mem) args)
                 (= "cell_add" name) (cells/add-tool (cells-mem) args)
                 (= "cell_show" name) (cells/show-tool (cells-mem) args)
                 (= "cell_drop" name) (cells/drop-tool (cells-mem) args)
                 (= "cell_keep" name) (cells/keep-tool (cells-mem) args)
                 (= "loop_get" name) (loop/get-tool proj-root args)
                 (= "loop_set" name) (loop/set-tool proj-root args)

                 (= "read_file" name) (or (tools/validate-tool-args name args)
                                           (tools/read-file proj-root args))
                 (= "edit_file" name) (or (tools/validate-tool-args name args)
                                           (tools/edit-file proj-root args))
                 (= "write_file" name) (or (tools/validate-tool-args name args)
                                            (tools/write-file proj-root args))
                 (= "grep" name) (or (tools/validate-tool-args name args)
                                      (tools/grep proj-root args))
                 (= "outline" name) (or (tools/validate-tool-args name args)
                                         (tools/outline proj-root args))
                 (= "webfetch" name)
                 (let [w (wf/build-argv (:url args))]
                   (if-let [r (:refusal w)]
                     {:status :error :error r}
                     (shell-exec "run_shell" {:argv (:argv w)})))
                 (= "list_tools" name) (tools/list-tools)

                 (= "sandbox_status" name)
                 (if sandbox
                   (let [st ((:sandbox-status sandbox))]
                     (if st
                       {:status :ok :exit 0 :stdout (pr-str st) :stderr ""}
                       {:status :error :error "sandbox VM not booted yet"}))
                   {:status :error :error "no sandbox (running with host exec)"})

                 ;; the guest's memory: re-boot it at a new allocation, or report
                ;; the current one. Host-side, like sandbox_status: the VM is a
                ;; host resource, not something inside the guest.
                (= "sandbox_memory" name)
                (if sandbox
                  (smem/set! sandbox-cfg sandbox args)
                  {:status :error :error "no sandbox (running with host exec)"})

                (= "eval_self" name)
                 (try
                   ;; bounded: a self-edit that hangs (an infinite loop, a
                   ;; blocking call) reports :timeout instead of pinning the
                   ;; turn thread; the form may still be running in the
                   ;; background, so validate/checkpoint are skipped on timeout
                   ;; bounded on a DEDICATED daemon thread, not the shared agent
                   ;; pool: a saturated pool would leave the deref waiting on a
                   ;; thread that never runs, and the form is cancelled on timeout
                   ;; so a hung self-edit stops pinning a core instead of running
                   ;; on forever in the background.
                   (let [res (atom ::timeout)
                         t (Thread. (fn [] (try (reset! res (host/eval-string (str (:code args))))
                                                (catch Throwable _ nil))))]
                     (.setDaemon t)
                     (.start t)
                     (.join t 30000)
                     (when (.isAlive t) (.interrupt t))
                     (let [r @res]
                       (if (= r ::timeout)
                       {:status :error :exit 124
                        :error "eval_self timed out after 30s (not persisted): the form may still be running — simplify it or run it via run_shell"}
                       (do
                         (self/validate-harness!)
                         (self/checkpoint! (some-> @stores :dir))
                         {:status :ok :exit 0 :stdout (pr-str r) :stderr ""}))))
                   (catch Exception e
                     ;; fail fast: a broken self-edit is never checkpointed, so
                     ;; the persisted world image stays the last good epoch
                     {:status :error :error (str "eval_self failed (not persisted): " (ex-message e))}))

                 (= "improvements" name)
                 {:status :ok :exit 0 :stdout (pr-str (self/improvement-summaries proj-root)) :stderr ""}

                 (= "improvement_show" name)
                 (if-let [n (self/show-improvement proj-root (:id args))]
                   {:status :ok :exit 0 :stdout (pr-str n) :stderr ""}
                   {:status :error :error (str "no improvement " (pr-str (:id args)))})

                 (= "session_recall" name)
                 {:status :ok :exit 0
                  :stdout (recall/session-recall (session/history @stores thread-id) args)
                  :stderr ""}


                 (= "snapshot" name) (snapshot-tool @stores thread-id)
                 (= "restore" name) (restore-tool @stores thread-id args)
                 (= "load_skill" name) (tools/load-skill-tool proj-root args)
                 (= "skills" name) (tools/skills-tool)
                 (= "run_workflow" name) (tools/run-workflow args)

                 ;; a loaded skill tool, then a loaded cell tool, else the static dispatch
                 :else (or (tools/skill-exec name args)
                           (tools/cell-exec name args)
                           (when-let [_p (skill/load-bundle-for-tool proj-root name)]
                             (tools/skill-exec name args))
                           (tools/dispatch @hd proj-root @pool-ref name args))))
        opts (cond-> {:exec (fn [n a] (trace/with-span [_sp tracer (str "tool." n) {:tool n}] (clamp/clamp-result (exec n a) (tools/tool-result-limit)))) :session @stores :thread-id thread-id
                      :cwd root :proj-root proj-root :harness hd :board board
                      :boot-context boot-context
                      :add-egress! (when sandbox (:add-egress! sandbox))
                      :pool-info (when sandbox (:pool-info sandbox))
                      :warm! (when sandbox (:warm! sandbox))
                      :boot-state boot-state}
               sandbox-ctx (assoc :sandbox-context sandbox-ctx)
               (:model flags) (assoc :model (:model flags))
               (:base-url flags) (assoc :base-url (:base-url flags))
               (:system flags) (assoc :system (:system flags))
               (:wrap flags) (assoc :wrap (Long/parseLong (:wrap flags)))
               (:max-turns flags) (assoc :max-turns (Long/parseLong (:max-turns flags))))
        cfg (llm/ensure-model (config/resolve-chat (config/load-config opts) opts))]
    (when (and (not (models/local-endpoint? cfg))
               (or (not (:provider cfg)) (not (:base-url cfg)) (not (:api-key cfg))))
      (throw (ex-info (str "chat has no model configured yet.\n"
                           "  Add a chat block to ~/.faraday/settings.json:\n"
                           "    \"chat\": {\"provider\": \"<provider>\"}\n"
                           "  with a matching entry under \"providers\" and its api_key_env key\n"
                           "  (e.g. QWEN_API_KEY) in your environment, or a key under its alias\n"
                           "  in ~/.nodecode/auth.json. Run `faraday models` to list providers.")
                      {})))
    {:opts opts
     :thread-id thread-id
     :pool-ref pool-ref
     :close (fn []
              (when sandbox ((:close sandbox)))
              (when @stores
                (try (session/close! @stores thread-id) (catch Exception _ nil))))}))

(defn cmd-chat
  "Run the operator console, chat mode first (delegates to
  faraday.harness.console/run!). Flags as before: --model, --base-url, --system,
  --wrap, --max-turns, --exec sandbox|shell, --thread ID, --mount host:guest[:ro|rw]."
  [args]
  (let [{:keys [opts close thread-id pool-ref]} (setup-chat args)
        ;; the quit seam: console/run! hands the live session back here so the
        ;; quit path can drain a running turn before closing (see below)
        session-ref (atom nil)]
    ;; Signal-safe quit: SIGTERM/SIGINT/SIGHUP/SIGQUIT all run the runtime's
    ;; shutdown hooks, but the drain below only runs on the normal return path
    ;; of run!. This hook drains the live session on any of those signals, so a
    ;; turn is stopped at its next step boundary and persisted before the
    ;; process dies. SIGKILL is the kernel's and nobody can catch it.
    (try (.addShutdownHook (Runtime/getRuntime)
                           (Thread. (fn []
                                      (when-let [d (:drain! @session-ref)] (d)))
                                      "faraday-quit-drain"))
         (catch Throwable _ nil))
    (if-not (tui/usable-terminal?)
      (println "faraday chat needs a real terminal (stdin/stdout are not a tty).")
      (do
        ((requiring-resolve 'faraday.harness.console/run!)
         {:chat-opts opts :pool-ref pool-ref :session-ref session-ref})
        ;; Quit drain: a TUI that exits mid-turn leaves its turn running; stop
        ;; it at the next step boundary and let it persist its ledger BEFORE the
        ;; stores close and the agent pool shuts down - a turn outliving
        ;; shutdown-agents has its next future submission rejected (the
        ;; RejectedExecutionException that used to crash quitting sessions).
        (when-let [drain! (:drain! @session-ref)]
          (when (= :timeout (drain!))
            (println "faraday: a turn was still running past the drain budget; it will stop at its next step")))
        (close)
        (let [resume-args (loop [as (seq args) acc []]
                            (if-not as
                              acc
                              (let [a (first as)]
                                (cond
                                  (str/starts-with? a "--thread=") (recur (next as) acc)
                                  (= a "--thread") (recur (nnext as) acc)
                                  :else (recur (next as) (conj acc a))))))]
          (println "bye — resume with:")
          (println (str "  faraday chat"
                        (when (seq resume-args) (str " " (str/join " " resume-args)))
                        " --thread " (session/short-thread-id thread-id))))
        (shutdown-agents)))))
