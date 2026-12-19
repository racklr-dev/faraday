;; faraday.harness.mycelium-cells — command-backed cells for workflow manifests.
;;
;; A workflow manifest (.faraday/workflows/*.edn) is data: it names its cells
;; by id, and mycelium resolves each id against the process's cell registry.
;; Code-registered cells (defmethod mycelium.cell/cell-spec ...) live in
;; namespaces the chat cannot reach — that is the gap this namespace closes: a
;; cell whose body is a shell command, a script, or a constant value,
;; registered from a tool call (cell_register), persisted under
;; .faraday/mycelium-cells/, and re-registered at boot so every session's
;; manifests resolve.
;;
;; The pure seams (body-problems, def-problems, parse-output, outcome-for,
;; merge-run-result, cell-ids, missing-cell-ids) are functions of their inputs
;; alone; the impure side (run-body, register!, unregister!, reload-persisted!)
;; leans on them. The runner is thread-free by necessity — jolt's `future`
;; keeps the image alive past exit, and InputStream.available always reads 0
;; on a pipe — so a body's output lands in temp files and
;; waitFor(long, TimeUnit) bounds the run.
;;
;; A command/script cell is data-blind: the workflow's data map does not reach
;; the process (it would have to ride an env var — a later extension). Cells
;; are probes and leaves here; data-transforming steps stay code cells.
(ns faraday.harness.mycelium-cells
  {:author "racklr"}
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [mycelium.cell :as cell]
            [faraday.cells.registry :as reg])
  (:import [java.util.concurrent TimeUnit]))

;; -- the pure seams ------------------------------------------------------------

(def default-timeout-ms
  "A cell's body is a probe, not a workload: 30s is generous for one. A body
  past its deadline is destroyed and the run reports :timeout, so one hung
  probe never holds the workflow (and never holds the turn — the bounded
  runner caps the whole run on top)."
  30000)

(defn body-problems
  "The problems with a cell body: a map carrying exactly one of :command
  (non-blank string, run through sh -c), :script (non-blank path, resolved
  against the project root and executed), or :value (a map returned as the
  cell's output). Empty when well-formed."
  [body]
  (if-not (map? body)
    [{:problem :body-not-a-map :message "a body must be a map"}]
    (let [given (vec (keep (fn [k] (when (contains? body k) k))
                           [:command :script :value]))]
      (cond
        (empty? given)
        [{:problem :body-missing
          :message "a body needs exactly one of :command, :script or :value"}]
        (> (count given) 1)
        [{:problem :body-conflict
          :message (str "a body carries more than one of " (pr-str given)
                        " — pick exactly one")}]
        (:command body)
        (when-not (and (string? (:command body)) (not (str/blank? (:command body))))
          [{:problem :body-bad-command :message ":command must be a non-blank string"}])
        (:script body)
        (when-not (and (string? (:script body)) (not (str/blank? (:script body))))
          [{:problem :body-bad-script :message ":script must be a non-blank path"}])
        :else
        (when-not (map? (:value body))
          [{:problem :body-bad-value :message ":value must be a map"}])))))

(defn def-problems
  "The problems with a cell definition: :id a keyword, :body well-formed
  (body-problems), :doc a string when present, :timeout-ms a positive number
  when present. Empty when well-formed."
  [d]
  (cond
    (not (map? d)) [{:problem :not-a-map :message "cell definition must be a map"}]
    (not (keyword? (:id d)))
    [{:problem :bad-id :message ":id must be a keyword like :halo-health/probe"}]
    :else
    (vec (remove nil?
                 [(when-let [p (first (body-problems (:body d)))]
                    (assoc p :problem :bad-body))
                  (when (contains? d :doc)
                    (when-not (string? (:doc d))
                      {:problem :bad-doc :message ":doc must be a string"}))
                  (when (contains? d :timeout-ms)
                    (when-not (and (number? (:timeout-ms d)) (pos? (:timeout-ms d)))
                      {:problem :bad-timeout
                       :message ":timeout-ms must be a positive number"}))]))))

(defn problem-message
  "The human message of a problem map, for the tool surface."
  [p]
  (or (:message p) "cell definition invalid"))

(defn parse-output
  "A cell's stdout as data: JSON first with keywordized keys (what a probe
  prints, and what dispatch predicates want), then EDN (a map literal the body
  printed), else nil — a body whose stdout is neither rides as the raw :stdout
  string. Total on any input."
  [s]
  (let [s (str/trim (str s))]
    (when (seq s)
      (or (try (let [v (json/read-str s :key-fn keyword)]
                 (when (map? v) v))
               (catch Exception _ nil))
          (try (let [v (edn/read-string s)]
                 (when (map? v) v))
               (catch Exception _ nil))))))

(defn outcome-for
  "A cell run's outcome: the parsed output's own :outcome when it carries one,
  else :ok on exit 0, :fail on a nonzero exit, :timeout when the body was
  killed at its deadline. Total on any input."
  [parsed timed-out? exit]
  (cond
    timed-out? :timeout
    (and (map? parsed) (:outcome parsed)) (:outcome parsed)
    (zero? exit) :ok
    :else :fail))

(defn merge-run-result
  "PURE: the workflow data after one cell run. The parsed output is merged in
  first; the run's own facts are set last so they always survive a collision
  with the output's keys: :exit (nil when the body was killed), :stdout,
  :timed-out?, and :outcome — the label dispatch routes on, which is the
  parsed output's own :outcome when it carries one (a probe declares its
  verdict), else :ok on exit 0, :fail on a nonzero exit, :timeout when the
  body was killed at its deadline."
  [data parsed timed-out? exit stdout]
  (let [d (or data {})
        d (if (map? parsed) (merge d parsed) d)]
    (assoc d
           :exit (when-not timed-out? exit)
           :stdout stdout
           :timed-out? (boolean timed-out?)
           :outcome (outcome-for parsed timed-out? (or exit -1)))))

(defn cell-ids
  "The cell ids a manifest references, from its :cells map — bare keywords or
  {:id kw} refs — in map order."
  [m]
  (vec (keep (fn [r] (cond (keyword? r) r
                           (and (map? r) (keyword? (:id r))) (:id r)))
             (vals (when (map? m) (:cells m))))))

(defn missing-cell-ids
  "The manifest's cell ids that `registered` does not know — the gate's
  'not found in registry' failures, named before the run so the error can
  point at cell_register."
  [m registered]
  (vec (remove (set registered) (cell-ids m))))

;; -- the runner ------------------------------------------------------------------

(defn- script-path
  "A :script body's path resolved against the project root (absolute passes
  through)."
  [root body]
  (let [s (str (:script body))]
    (if (str/starts-with? s "/") s (str root "/" s))))

(defn- check-script!
  "Throw unless a :script body exists under root and is executable."
  [root body]
  (let [f (java.io.File. (script-path root body))]
    (when-not (.isFile f)
      (throw (ex-info (str "cell script " (:script body) " does not exist under " root) {})))
    (when-not (.canExecute f)
      (throw (ex-info (str "cell script " (:script body)
                           " is not executable — chmod +x it") {})))))

(defn- check-body!
  "The early body check register! runs, so a missing or non-executable script
  fails at registration instead of at the first run. :command and :value have
  nothing to check on disk."
  [root body]
  (when (contains? body :script) (check-script! root body)))

(defn run-body
  "Run a cell body in `root`, bounded by :timeout-ms (default
  default-timeout-ms). stdout and stderr land in temp files — a drained pipe
  is the only deadlock-free capture on jolt, and available reads 0 on one —
  and a body past its deadline is destroyed. Returns {:exit :stdout :stderr
  :timed-out?}; :exit is nil when the body was killed. Throws on a body that
  cannot run (a missing or non-executable script)."
  [root body & {:keys [timeout-ms] :or {timeout-ms default-timeout-ms}}]
  (check-body! root body)
  (let [argv (cond (:command body) ["sh" "-c" (str (:command body))]
                   (:script body) [(script-path root body)]
                   :else nil)
        out (java.io.File/createTempFile "faraday-cell" ".out")
        err (java.io.File/createTempFile "faraday-cell" ".err")
        pb (ProcessBuilder. (into-array String argv))
        _ (.redirectOutput pb out)
        _ (.redirectError pb err)
        _ (.directory pb (io/file root))
        p (.start pb)
        exited (.waitFor p (long timeout-ms) TimeUnit/MILLISECONDS)
        timed-out? (not exited)]
    (when timed-out?
      (.destroyForcibly p)
      (.waitFor p))
    (let [r {:exit (when-not timed-out? (.exitValue p))
             :stdout (slurp out)
             :stderr (slurp err)
             :timed-out? timed-out?}]
      (io/delete-file out true)
      (io/delete-file err true)
      r)))

;; -- persistence -----------------------------------------------------------------

(defn cells-dir
  "Where persisted cell definitions live under a project root."
  [root]
  (str root "/.faraday/mycelium-cells"))

(defn persisted-path
  "The EDN file a cell id persists to: its slug under the cells dir (the
  keyword's leading colon stripped, so :halo-health/probe lands as
  halo-health-probe.edn)."
  [root id]
  (io/file (cells-dir root)
           (str (reg/slug (str/replace-first (str id) ":" "")) ".edn")))

(defn- spec-for
  "The mycelium cell spec for a definition. The handler runs the body at call
  time — a script edited on disk is picked up on the next run — bounded by
  :timeout-ms, and folds the run's facts + parsed output into the data."
  [root def]
  {:id      (:id def)
   :handler (fn [_resources data]
              (let [body (:body def)]
                (if (contains? body :value)
                  (merge-run-result data (:value body) false 0 nil)
                  (let [r (run-body root body :timeout-ms (or (:timeout-ms def)
                                                              default-timeout-ms))
                        parsed (parse-output (:stdout r))]
                    (merge-run-result data parsed (:timed-out? r) (:exit r)
                                      (:stdout r))))))
   :schema  {:input [:map] :output [:map]}
   :doc     (:doc def)})

(defn register!
  "Validate a definition, register its cell in the live mycelium registry, and
  persist it under root/.faraday/mycelium-cells/ so boot reloads it.
  Re-registering an id replaces its spec — what a definition edit wants.
  Returns the definition. Throws over the first problem (def-problems) or a
  body that cannot run (check-body!)."
  [root def]
  (when-let [p (first (def-problems def))]
    (throw (ex-info (problem-message p) {:problem p})))
  (check-body! root (:body def))
  (let [id (:id def)
        d (io/file (cells-dir root))]
    (.mkdirs d)
    (cell/register-spec! id (spec-for root def))
    (spit (persisted-path root id)
          (pr-str (select-keys def [:id :doc :body :timeout-ms])))
    def))

(defn unregister!
  "Drop a cell from the live registry and delete its persisted definition.
  Returns the id."
  [root id]
  (cell/remove-cell! id)
  (let [f (persisted-path root id)]
    (when (.exists f) (io/delete-file f)))
  id)

(defn list-registered
  "The live registry's cells, sorted by id: [{:id :persisted? :doc}]."
  [root]
  (->> (cell/list-cells)
       (map (fn [id]
              (let [spec (cell/get-cell id)]
                {:id id
                 :persisted? (.exists (persisted-path root id))
                 :doc (:doc spec)})))
       (sort-by (fn [x] (str (:id x))))
       vec))

(defn reload-persisted!
  "The boot seam: re-register every persisted definition under root, so a
  workflow manifest's :cells resolve in every session. A definition whose body
  no longer resolves (a missing script, malformed EDN) is skipped with a log
  line — boot never crashes over a cell, and its file stays for a fix.
  Returns {:loaded [ids] :skipped [{:name :reason}]}."
  ([root] (reload-persisted! root println))
  ([root log]
   (let [d (io/file (cells-dir root))]
     (if-not (.isDirectory d)
       {:loaded [] :skipped []}
       (let [fs (->> (file-seq d)
                     (filter #(.isFile ^java.io.File %))
                     (filter #(str/ends-with? (.getName ^java.io.File %) ".edn"))
                     (sort-by #(.getName ^java.io.File %))
                     vec)]
         (loop [fs fs loaded [] skipped []]
           (if-let [f (first fs)]
             (let [r (try (let [def (edn/read-string (slurp f))]
                            (register! root def)
                            {:id (:id def)})
                          (catch Exception e
                            {:skip {:name (.getName ^java.io.File f)
                                    :reason (or (ex-message e) "?")}}))]
               (recur (rest fs)
                      (if-let [id (:id r)] (conj loaded id) loaded)
                      (if-let [s (:skip r)] (conj skipped s) skipped)))
             {:loaded loaded :skipped skipped})))))))

;; -- the tool surface -------------------------------------------------------------
;; Each tool returns the run_shell result shape, like the workflow tools.

(defn- ok [s] {:status :ok :exit 0 :stdout (str s) :stderr ""})
(defn- err [s] {:status :error :exit 1 :stdout "" :stderr (str s) :error (str s)})

(defn- cell-id-of
  "A tool :cell arg as a keyword, or nil when it is not one."
  [arg]
  (cond (keyword? arg) arg
        (string? arg) (when-not (str/blank? arg) (keyword arg))
        :else nil))

(defn tool-cell-register
  "cell_register: register a mycelium workflow cell so a manifest's :cells can
  resolve it. :cell is the id (\"ns/name\"), :body one of {:command \"sh -c
  string\"} | {:script \"path under the project root\"} | {:value {...}}, with
  optional :doc and :timeout-ms. Registered live and persisted under
  .faraday/mycelium-cells/ for boot to reload."
  [root args]
  (try
    (let [id (cell-id-of (:cell args))]
      (if-not id
        (err "cell_register: :cell must be an id like \"halo-health/probe\"")
        (let [def (cond-> {:id id :body (:body args)}
                    (:doc args) (assoc :doc (:doc args))
                    (:timeout-ms args) (assoc :timeout-ms (:timeout-ms args)))]
          (register! root def)
          (ok (str "registered " id " — body " (pr-str (:body def))
                   " — persisted to " (.getPath (persisted-path root id))
                   "; workflow manifests resolve it now, and boot reloads it")))))
    (catch Exception e
      (err (str "cell_register: " (or (ex-message e) "?"))))))

(defn tool-cell-unregister
  "cell_unregister: drop a cell from the live registry and its persisted
  definition. Errors when the cell was neither registered nor persisted."
  [root args]
  (try
    (let [id (cell-id-of (:cell args))]
      (if-not id
        (err "cell_unregister: :cell must be an id like \"halo-health/probe\"")
        (let [f (persisted-path root id)]
          (if (and (nil? (cell/get-cell id)) (not (.exists f)))
            (err (str "cell_unregister: no cell " (pr-str (str id))
                      " registered or persisted"))
            (do (unregister! root id)
                (ok (str "unregistered " id " — removed from the registry and "
                         (cells-dir root))))))))
    (catch Exception e
      (err (str "cell_unregister: " (or (ex-message e) "?"))))))

(defn tool-cell-registry
  "cell_registry: list the live mycelium cells — the ids a manifest's :cells
  resolve against — marking which are persisted under .faraday/mycelium-cells."
  [root _args]
  (try
    (let [cs (list-registered root)]
      (ok (if (seq cs)
            (str/join "\n"
                      (map (fn [{:keys [id persisted? doc]}]
                             (str id (when persisted? "  (persisted)")
                                  (when doc (str "  — " doc))))
                           cs))
            "(no mycelium cells registered — register one with cell_register)")))
    (catch Exception e
      (err (str "cell_registry: " (or (ex-message e) "?"))))))

;; -- the tool specs -----------------------------------------------------------------
;; Shaped like tools.clj's tool-specs entries so the catalog folds them in
;; without a second schema path.

(defn- obj [props] {:type "object" :properties props})
(defn- req [props required] (assoc (obj props) :required (vec required)))

(def cell-tool-specs
  "The mycelium cell-registry tools, in the tools.clj tool-spec shape."
  [{:name "cell_register"
    :desc "register a mycelium workflow cell (not a Context cell) so a workflow manifest's :cells can resolve it: :body is {:command \"sh -c ...\"} | {:script \"path\"} | {:value {...}} — a command/script cell runs the process (cwd = project root, data-blind) and its stdout rides the workflow data; registered live + persisted to .faraday/mycelium-cells for boot reload"
    :args "{:cell \"halo-health/probe\" :doc \"probe the box\" :body {:script \"scripts/halo-health.sh\"} :timeout-ms 30000}"
    :parameters (req {:cell {:type "string"}
                      :doc {:type "string"}
                      :body {:type "object"}
                      :timeout-ms {:type "integer"}}
                     ["cell" "body"])}
   {:name "cell_unregister"
    :desc "remove a mycelium workflow cell from the live registry and .faraday/mycelium-cells"
    :args "{:cell \"halo-health/probe\"}"
    :parameters (req {:cell {:type "string"}} ["cell"])}
   {:name "cell_registry"
    :desc "list the live mycelium workflow cells (ids + which are persisted) — the ids a manifest's :cells resolve against"
    :args "{}"
    :parameters (obj {})}])
