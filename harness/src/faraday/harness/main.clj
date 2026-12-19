;; faraday.harness.main — the runnable faraday CLI harness.
;; `jolt -M:harness -- <command> [args]` (or bin/faraday <command> [args]).
;; Commands: init, project, scope, hook, task, hooks-for, run, board, help.
;; `run` is the end-to-end honesty path: task start -> resolve scope hooks ->
;; compile the middleware spine (faraday.agent.mw) -> launch the loop over the
;; scheduler -> fire per-cell hooks -> record every hook_runs row -> extract
;; memory -> finalize with expected⊆ran and blocking⊆pass.
;;
;; Cell granularity: hooks fire per-cell through faraday.agent.mw/wrap-guardrails
;; (orient/step/invoke/finalize/judge). Non-command hooks (middleware, predicate,
;; contract) are recorded honestly as :skip, so they never block a turn.
(ns faraday.harness.main
  (:require [faraday.harness :as h]
            [faraday.harness.gates :as gates]
            [faraday.harness.run :as run]
            [faraday.harness.supervisor :as sup]
            [faraday.harness.model-proposer :as mp]
            [faraday.harness.chat :as chat]
            [faraday.harness.cli :as cli]
            [faraday.harness.config :as config]
            [faraday.harness.gateway :as gateway]
            [faraday.harness.llm :as llm]
            [faraday.harness.models :as models]
            [faraday.harness.image :as image]
            [faraday.harness.headless :as headless]
            [faraday.harness.exit-log :as exit-log]
            [faraday.harness.crashlog :as crashlog]
            [faraday.harness.tools :as tools]
            [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.tools.cli :refer [parse-opts]]
            [clojure.string :as str]
            [clojure.java.io :as io]
            [fipp.edn :as fipp]
            [glimmer-tui.terminal :as term]))

;; -- argv --------------------------------------------------------------------

(defn parse-args
  "Parse args against a tools.cli option spec; return {:positional :flags :errors}."
  [spec args]
  (let [{:keys [options arguments errors]} (parse-opts args spec)]
    {:positional arguments :flags options :errors errors}))

(defn flag [flags k] (get flags k))
(defn- edn-flag [flags k] (when-let [v (get flags k)] (edn/read-string v)))
(defn- parse-long* [s] (when s (Long/parseLong (str s))))

(defn- invocation-cwd
  "The directory the operator invoked faraday from: FARADAY_CWD (set by
  bin/faraday), else the process cwd. Project discovery walks up from here,
  not from the tool's repo root."
  []
  (or (not-empty (System/getenv "FARADAY_CWD"))
      (System/getProperty "user.dir")))

;; -- project root + db -------------------------------------------------------

(defn- find-project-root
  "Walk up from the invocation cwd to the first directory containing
  .faraday/harness.db."
  []
  (loop [dir (.getCanonicalFile (io/file (invocation-cwd)))]
    (let [db (io/file dir ".faraday" "harness.db")]
      (cond
        (.exists db) (.getCanonicalPath dir)
        (nil? (.getParentFile dir))
        (throw (ex-info "no .faraday/harness.db found (run `faraday init` first)" {}))
        :else (recur (.getParentFile dir))))))

(defn- open-db
  ([] (h/new-harness {:path (str (find-project-root) "/.faraday/harness.db")}))
  ([root] (h/new-harness {:path (str root "/.faraday/harness.db")})))

(defn- current-project [hd root]
  (or (h/project-by-root hd root)
      (throw (ex-info (str "no project registered for " root "; run `faraday init`") {}))))

(defn- usage []
  (println (cli/help-text cli/commands)))

;; -- commands ----------------------------------------------------------------

(def ^:private init-spec
  [["-r" "--root DIR" "project root directory"]
   ["-n" "--name NAME" "project name"]
   ["-m" "--default-manifest M" "default manifest name"]])

(defn init-project!
  "The one init sequence: create .faraday/harness.db in root, register the
  project (name defaulting to the directory's name, manifest defaulting to
  \"default\"), add its root scope and seed the default gates. Returns the
  project map. `faraday init` runs this; `faraday chat` auto-runs it on a
  directory that has no project yet (see faraday.harness.chat/setup-chat), so
  the first chat in a fresh folder works without the incantation."
  ([root] (init-project! root nil nil))
  ([root name dm]
   (let [name (or name (.getName (io/file root)))
         dm (or dm "default")
         hd (h/new-harness {:path (str root "/.faraday/harness.db")})
         p (h/project-add! hd {:root-path root :name name :default-manifest dm})]
     (let [rs (h/scope-add! hd {:project-id (:id p) :rel-path "" :is-root true :meta {}})]
       (gates/seed-default-gates! hd (:id p) (:id rs)))
     p)))

(defn- cmd-init [args]
  (let [{:keys [flags]} (parse-args init-spec args)
        root (.getCanonicalPath (io/file (or (flag flags :root) (invocation-cwd))))]
    (fipp/pprint (init-project! root (flag flags :name) (flag flags :default-manifest)))))

(defn- cmd-project [args]
  (let [sub (first args)]
    (if (= sub "add")
      (cmd-init (rest args))
      (let [root (find-project-root)
            hd (open-db root)]
        (fipp/pprint (current-project hd root))))))

(def ^:private scope-spec
  [["-r" "--rel-path P" "scope rel path"]
   ["-m" "--meta EDN" "scope meta (EDN)"]
   ["--root" "mark this scope as the project root"]])

(defn- cmd-scope [args]
  (let [{:keys [positional flags]} (parse-args scope-spec args)
        sub (first positional)
        root (find-project-root)
        hd (open-db root)
        p (current-project hd root)]
    (case sub
      "add" (fipp/pprint (h/scope-add! hd {:project-id (:id p)
                                   :rel-path (or (flag flags :rel-path) (second positional))
                                   :meta (edn-flag flags :meta)
                                   :is-root (boolean (flag flags :root))}))
      "list" (doseq [s (h/scope-list hd (:id p))] (fipp/pprint s))
      "set-meta" (let [scope-id (:id (h/scope-by-rel hd (:id p)
                                                      (or (flag flags :rel-path) (second positional))))]
                   (fipp/pprint (h/scope-set-meta! hd scope-id (edn-flag flags :meta))))
      (usage))))

(def ^:private hook-spec
  [["-s" "--scope S" "scope rel path"]
   ["--scope-id ID" "scope id (overrides --scope)"]
   ["-r" "--rel-path P" "scope rel path"]
   ["-c" "--cell C" "cell name (default *)"]
   ["-p" "--position POS" "position (default pre)"]
   ["-k" "--kind K" "hook kind"]
   ["--how EDN" "hook how (EDN)"]
   ["--why S" "hook why"]
   ["-g" "--gate G" "gate (default advisory)"]
   ["--priority N" "priority"]
   ["--timeout-ms N" "timeout ms"]])

(defn- cmd-hook [args]
  (let [{:keys [positional flags]} (parse-args hook-spec args)
        sub (first positional)
        root (find-project-root)
        hd (open-db root)
        p (current-project hd root)]
    (case sub
      "add" (let [scope-id (or (flag flags :scope-id)
                               (:id (h/scope-by-rel hd (:id p) (or (flag flags :scope) (flag flags :rel-path)))))]
              (fipp/pprint (h/hook-add! hd {:project-id (:id p)
                                    :scope-id scope-id
                                    :cell (or (flag flags :cell) "*")
                                    :position (or (flag flags :position) "pre")
                                    :kind (flag flags :kind)
                                    :how (edn-flag flags :how)
                                    :why (flag flags :why)
                                    :gate (or (flag flags :gate) "advisory")
                                    :priority (parse-long* (flag flags :priority))
                                    :timeout-ms (parse-long* (flag flags :timeout-ms))})))
      "list" (doseq [hk (h/hook-list hd (:id p))] (fipp/pprint hk))
      "enable" (fipp/pprint (h/hook-set-enabled! hd (second positional) true))
      "disable" (fipp/pprint (h/hook-set-enabled! hd (second positional) false))
      "remove" (fipp/pprint (h/hook-remove! hd (second positional)))
      (usage))))

(def ^:private task-spec
  [["-s" "--scope S" "scope rel path"]
   ["-t" "--title S" "task title"]
   ["-b" "--body S" "task body"]
   ["-p" "--priority P" "priority (default normal)"]
   ["--epic ID" "epic id"]
   ["--manifest EDN" "manifest (EDN)"]
   ["--assignee A" "assignee"]
   ["--dedup-key K" "dedup key"]
   ["--status S" "status filter"]])

(defn- cmd-task [args]
  (let [{:keys [positional flags]} (parse-args task-spec args)
        sub (first positional)
        rest (rest positional)]
    (case sub
      "add" (let [root (find-project-root)
                  hd (open-db root)
                  p (current-project hd root)]
              (fipp/pprint (h/task-add! hd {:project-id (:id p)
                                    :scope-id (when-let [s (flag flags :scope)]
                                                (:id (h/scope-by-rel hd (:id p) s)))
                                    :title (or (flag flags :title) (first rest))
                                    :body (or (flag flags :body) "")
                                    :priority (or (flag flags :priority) "normal")
                                    :epic-id (flag flags :epic)
                                    :manifest (edn-flag flags :manifest)
                                    :assignee (flag flags :assignee)
                                    :dedup-key (flag flags :dedup-key)})))
      "list" (let [root (find-project-root)
                   hd (open-db root)
                   p (current-project hd root)]
               (doseq [t (h/task-list hd (:id p) :status (flag flags :status))] (fipp/pprint t)))
      "show" (fipp/pprint (h/task (open-db) (first rest)))
      "start" (fipp/pprint (h/task-start (open-db) (first rest)))
      "close" (fipp/pprint (h/task-set-status! (open-db) (first rest) "done"))
      "set-status" (fipp/pprint (h/task-set-status! (open-db) (first rest)
                                             (or (flag flags :status) (second rest))))
      (usage))))

(def ^:private hooks-for-spec
  [["-s" "--scope S" "scope rel path"]])

(defn- cmd-hooks-for [args]
  (let [{:keys [positional flags]} (parse-args hooks-for-spec args)
        root (find-project-root)
        hd (open-db root)
        p (current-project hd root)]
    (fipp/pprint (h/resolve-hooks hd (:id p) (or (first positional) (flag flags :scope) "")))))

(defn- cmd-board [args]
  (let [root (find-project-root)
        hd (open-db root)
        p (current-project hd root)
        tasks (h/task-list hd (:id p))]
    (doseq [status ["open" "in_progress" "blocked" "backlog" "done" "cancelled"]]
      (let [ts (filter #(= status (:status %)) tasks)]
        (println (str status " (" (count ts) ")"))
        (doseq [t ts]
          (println (str "  " (:id t) "  [" (:priority t) "] " (:title t)
                        (when (:scope_id t)
                          (str "  @ " (some-> (h/scope hd (:scope_id t)) :rel_path))))))))))

;; -- run: the honest end-to-end path -----------------------------------------

(defn run-task!
  "Delegate to faraday.harness.run/run-task! — the shared honesty path."
  [root task-id & {:keys [manifest exec]}]
  (run/run-task! root task-id :manifest manifest :exec exec))

(def ^:private run-spec
  [["-m" "--manifest FILE" "manifest file (EDN)"]
   ["-e" "--exec K" "exec backend: shell|sandbox"]])

(defn- cmd-run [args]
  (let [{:keys [positional flags]} (parse-args run-spec args)
        task-id (first positional)
        root (find-project-root)
        manifest (when-let [f (flag flags :manifest)] (edn/read-string (slurp f)))]
    (if-not task-id
      (usage)
      (let [summary (run-task! root task-id :manifest manifest :exec (flag flags :exec))]
        (fipp/pprint summary)
        (term/notify! (str "faraday run " task-id (if (:green? summary) " passed" " FAILED"))
                      (str "agent " (name (or (:agent-status summary) :unknown))
                           " · " (:hook-runs summary) " hook runs"))
        summary))))

;; -- agent: headless agent turns (no TUI) --------------------------------------

(def ^:private agent-spec
  [["-t" "--task ID" "board task id to work on"]
   ["-m" "--max-turns N" "max tool turns (default 16)"]
   ["-r" "--root DIR" "project root (default: discover from cwd)"]])

(defn- cmd-agent [args]
  (let [{:keys [positional flags]} (parse-args agent-spec args)
        root (or (flag flags :root) (find-project-root))
        hd (tools/open root)
        task-id (or (flag flags :task) (first positional))
        task (when task-id (h/task hd task-id))
        max-turns (when-let [n (flag flags :max-turns)] (Long/parseLong (str n)))
        prompt (if task (headless/task-prompt task) (first positional))]
    (when (and (flag flags :task) (not task))
      (binding [*out* *err*] (println "faraday: no board task" (flag flags :task)))
      (System/exit 1))
    (when-not prompt
      (usage))
    (let [r (headless/run-agent! (cond-> {:prompt prompt :root root}
                                   max-turns (assoc :max-turns max-turns)))]
      (println "faraday agent:" (:calls r) "tool calls")
      (doseq [a (:actions r)]
        (println "  ->" (pr-str (select-keys a [:tool-call :tool-calls :done]))))
      (println "result:" (:result r))
      r)))

;; -- improve: the self-improvement gate --------------------------------------

(def ^:private improve-spec
  [["-p" "--proposer K" "proposer: budget|model"]
   ["-d" "--delta N" "budget delta"]
   ["--model M" "model name"]
   ["--base-url U" "base url"]
   ["-n" "--n N" "number of trials"]])

(defn- cmd-improve [args]
  (let [{:keys [positional flags]} (parse-args improve-spec args)
        task-id (first positional)
        root (find-project-root)]
    (if-not task-id
      (usage)
      (let [proposer-kind (or (flag flags :proposer) "budget")
            proposer (case proposer-kind
                       "budget" (sup/budget-relaxer :delta (parse-long* (flag flags :delta)))
                       "model" (mp/model-proposer {:model (flag flags :model)
                                                       :base-url (flag flags :base-url)})
                       (throw (ex-info "unknown proposer (want budget|model)"
                                       {:proposer proposer-kind})))]
        (let [summary (sup/improve! {:root root
                                     :task-id task-id
                                     :n (parse-long* (flag flags :n))
                                     :proposer proposer})]
          (fipp/pprint summary)
          (term/notify! (str "faraday improve " task-id " complete"))
          summary)))))

;; -- config: the resolved settings.json surface ---------------------------------

(defn- redact-keys
  "Replace :api-key values with :<set> or :<unset> so a config dump never
  prints a secret; recurse into maps and map values."
  [m]
  (reduce-kv
   (fn [acc k v]
     (assoc acc k
            (cond
              (= :api-key k) (if (seq (str v)) "<set>" "<unset>")
              (map? v) (redact-keys v)
              :else v)))
   {} m))

(def ^:private config-spec
  [["--check" "validate the settings.json surface"]
   ["-p" "--provider P" "provider name"]
   ["-r" "--role R" "role name"]
   ["-a" "--agent A" "agent name"]])

;; -- models -------------------------------------------------------------------

(def ^:private models-spec
  [["-p" "--provider NAME" "a configured alias, a models.dev provider id, a search pattern, or local"]
   ["-u" "--base-url URL" "live /models discovery from a running server"]
   ["-m" "--model ID" "with -u/-p: the verdict on this id against the listing"]
   ["-k" "--api-key KEY" "the key the listing endpoint requires"]])

(def ^:private catalog-cache
  "The models.dev catalog cache: https://models.dev/api.json, refetched on
  every run, kept for offline fallback."
  (io/file (System/getProperty "user.home") ".faraday" "models.dev.json"))

(defn- fetch-catalog
  "The models.dev catalog: fetch api.json over curl and refresh the cache; a
  failed fetch falls back to the cache, so `faraday models` works offline."
  []
  (let [fetched (try (llm/curl-get-url "https://models.dev/api.json")
                     (catch Exception _ nil))]
    (if fetched
      (do (try (.mkdirs (.getParentFile catalog-cache)) (catch Exception _ nil))
          (spit catalog-cache fetched)
          (json/read-str fetched))
      (or (try (json/read-str (slurp catalog-cache)) (catch Exception _ nil))
          (throw (ex-info "could not fetch https://models.dev/api.json and no cache exists" {}))))))

(defn- catalog-line
  "One catalog row as a line: id, context, per-million-token costs, tools."
  [r]
  (str (:id r)
       (when-let [c (:context r)] (str "  ctx " c))
       (when-let [i (:input-cost r)] (str "  $" i "/M in"))
       (when-let [o (:output-cost r)] (str "  $" o "/M out"))
       (when (:tool-call r) "  tools")))

(defn- print-listing
  "One served id per line, then the verdict on --model when one was given."
  [url ms model]
  (if (seq ms)
    (do (doseq [m ms] (println m))
        (when-let [bad (and model (models/check-offered ms model))]
          (println (str "faraday: " bad))))
    (println (str "the server at " url " serves no models"))))

(defn- cmd-models [args]
  (let [{:keys [positional flags]} (parse-args models-spec args)
        provider (or (flag flags :provider) (first positional))
        base-url (flag flags :base-url)
        model (flag flags :model)
        key (flag flags :api-key)
        settings (config/load-config {})]
    (cond
      ;; live discovery: what is the server serving? A keyed endpoint — a tailnet
      ;; service — gets the key its provider block declares, so enumeration works
      ;; there instead of answering 401.
      (or base-url (= provider "local"))
      (let [url (or base-url
                    (get-in settings [:providers :local :base-url])
                    "http://localhost:8000/v1")
            ms (llm/local-models {:provider :local
                                  :base-url url
                                  :api-key (or key (config/provider-key-for-url url))})]
        (if-let [bad (and model (models/check-model-id model ms nil))]
          (println (str "faraday: " bad))
          (print-listing url ms model)))

      ;; a configured alias enumerates its own listing — the lane's own word;
      ;; a models.dev provider id lists its models; anything else searches
      provider
      (let [entry (get-in settings [:providers (keyword provider)])
            url (:base-url entry)
            catalog (fetch-catalog)
            live (when (models/listable? {:base-url url})
                   (try (llm/local-models {:base-url url
                                           :api-key (or key (config/provider-key-for-url url))})
                        (catch Exception e
                          (println (str "faraday: listing " url " failed: " (ex-message e)))
                          nil)))]
        (cond
          ;; the server answered: its ids are the answer, empty included
          (some? live)
          (print-listing url live model)

          (contains? catalog provider)
          (let [rows (models/catalog-rows (get catalog provider))]
            (if (seq rows)
              (doseq [r rows] (println (catalog-line r)))
              (println (str "no models match " provider))))

          :else
          (let [rows (models/catalog-search catalog provider)]
            (if (seq rows)
              (doseq [r rows] (println (catalog-line r)))
              (println (str "no models match " provider))))))

      ;; no provider: the provider landscape
      :else
      (let [catalog (fetch-catalog)]
        (doseq [[pid entry] (sort catalog)]
          (println (str pid " — " (count (get entry "models" {})) " models"
                        (when-let [n (get entry "name")] (str " (" n ")"))
                        (when-let [e (get entry "env")]
                          (str "  key: " (if (sequential? e) (str/join "," e) e))))))))))

(defn- cmd-config [args]
  (let [{:keys [positional flags]} (parse-args config-spec args)
        sub (first positional)
        root (try (find-project-root) (catch Exception _ nil))
        opts (cond-> {} root (assoc :project-root root))
        cfg (config/load-config opts)]
    (cond
      (flag flags :check)
      (let [problems (config/validate-config cfg)]
        (if (empty? problems)
          (println "config: OK")
          (doseq [p problems] (println "config: problem:" p))))

      (= sub "provider")
      (fipp/pprint (redact-keys (config/resolve-provider cfg (or (flag flags :provider)
                                                         (second positional)) opts)))

      (= sub "role")
      (fipp/pprint (redact-keys (config/resolve-role cfg (or (flag flags :role)
                                                     (second positional)) opts)))

      (= sub "agent")
      (fipp/pprint (redact-keys (config/resolve-agent cfg (or (flag flags :agent)
                                                      (second positional)) opts)))

      (= sub "model-step")
      (let [ms (config/model-step-opts cfg opts #(llm/provider %))]
        (fipp/pprint (redact-keys
              {:providers (keys (:providers ms))
               :role-config (into {} (map (fn [[k v]] [k (if (map? v) (:provider v) v)])
                                          (:role-config ms)))
               :escalation-ladder (:escalation-ladder ms)
               :max-repairs (:max-repairs ms)
               :max-escalations (:max-escalations ms)
               :breaker-threshold (:breaker-threshold ms)})))

      :else
      (do
        (println "faraday config — resolved settings.json surface")
        (println "providers: " (pr-str (sort (keys (:providers cfg)))))
        (println "roles:     " (pr-str (into {} (map (fn [[k v]]
                                                        [k (if (map? v) (:provider v) v)])
                                                      (:roles cfg)))))
        (println "agents:    " (pr-str (sort (keys (:agents cfg)))))
        (println "escalation:" (pr-str (config/resolve-escalation cfg)))
        (doseq [p (config/validate-config cfg)]
          (println "config: problem:" p))))))

;; -- world: the jolt-image migration surface ----------------------------------

(def ^:private world-spec
  [["-d" "--dir D" "session directory"]])

(defn- cmd-world [args]
  (let [{:keys [positional flags]} (parse-args world-spec args)
        sub (first positional)
        root (try (find-project-root) (catch Exception _ (invocation-cwd)))
        dir (or (flag flags :dir) (str root "/.faraday/session"))]
    (case sub
      "scan" (let [s (image/world-scan)]
               (if (empty? s)
                 (println "world scan: clean — every loaded faraday var travels")
                 (do (println (str "world scan: " (count s) " finding(s)"))
                     (doseq [f s] (fipp/pprint f)))))
      "dump" (let [{:keys [path stubbed]} (image/world-dump! dir)]
               (println (str "world image " path))
               (when (seq stubbed)
                 (println (str "  " (count stubbed) " stub(s):"))
                 (doseq [s stubbed] (fipp/pprint s))))
      "restore" (let [path (or (second positional) (str dir "/world.jimg"))
                      n (image/world-restore! path)]
                  (println (str "restored " n " vars from " path))
                  (when-let [st (seq (image/stubs))]
                    (println (str (count st) " unresolved stub(s):"))
                    (doseq [s st] (fipp/pprint s))))
      "stubs" (let [st (image/stubs)]
                (if (seq st)
                  (doseq [s st] (fipp/pprint s))
                  (println "(no unresolved stubs)")))
      (usage))))

;; -- dispatch ----------------------------------------------------------------

(defn -main [& args]
  ;; exit hygiene: every faraday process leaves its reason in
  ;; ~/.cache/faraday/exit.log - a SIGKILL still leaves nothing (the kernel's
  ;; doing), but every teardown and every SIGHUP/SIGQUIT is now attributed
  (exit-log/install! (first args))
  ;; arm the native crashdump: a glibc abort or SIGSEGV now leaves a backtrace in
  ;; ~/.cache/faraday/crash.log instead of dying silently (nc-B076)
  (crashlog/install!)
  (try
    (let [args (vec args)]
      (if (empty? args)
        (usage)
        (case (first args)
          "init" (cmd-init (rest args))
          "project" (cmd-project (rest args))
          "scope" (cmd-scope (rest args))
          "hook" (cmd-hook (rest args))
          "task" (cmd-task (rest args))
          "hooks-for" (cmd-hooks-for (rest args))
          "run" (cmd-run (rest args))
          "improve" (cmd-improve (rest args))
          "board" (cmd-board (rest args))
          "agent" (cmd-agent (rest args))
          "chat" (chat/cmd-chat (rest args))
          "gateway" (gateway/cmd-gateway (rest args))
          "config" (cmd-config (rest args))
          "models" (cmd-models (rest args))
          "world" (cmd-world (rest args))
          "help" (usage)
          (do (println "unknown command:" (first args))
              (usage)))))
    (catch Exception e
      (exit-log/log-exit! (first args) (str "exception: " (or (ex-message e) (str e))))
      (binding [*out* *err*]
        (println "faraday: error:" (or (ex-message e) (str e))))
      (System/exit 1))))
