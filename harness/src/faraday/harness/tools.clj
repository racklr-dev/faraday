;; faraday.harness.tools — the chat's non-shell tools.
;; The taskboard/scope/hook surface of the harness DB (faraday.harness) reified
;; as tool-callable functions. Each tool returns the same shape the chat's
;; tool loop already expects from run_shell: {:status :ok|:error :exit int
;; :stdout/:stderr/:error}. Shell stays sandboxed; these run host-side against
;; .faraday/harness.db.
(ns faraday.harness.tools
  (:require [faraday.harness :as h]
            [faraday.bus :as bus]
            [faraday.harness.scan :as scan]
            [faraday.harness.skill :as skill]
            [faraday.cells.loader :as cell-loader]
            [faraday.harness.paren :as paren]
            [faraday.ensemble :as ensemble]
            [faraday.mycelium :as fm]
            [faraday.harness.workflow-tools :as wt]
            [faraday.harness.mycelium-cells :as mc]
            [mycelium.core :as myc]
            [mycelium.cell :as mcell]
            [faraday.agent.projection :as projection]
            [faraday.calculus.clamp :as clamp]
            [clojure.string :as str]))

(declare paren-repair-note)

(defn find-root
  "Walk up from `start` to the nearest directory with .faraday/harness.db; if
  none, return `start` (a fresh DB can be init'd there)."
  [start]
  (let [start (.getCanonicalPath (java.io.File. start))]
    (loop [dir (.getCanonicalFile (java.io.File. start))]
      (let [db (java.io.File. (java.io.File. dir ".faraday") "harness.db")]
        (cond
          (.isFile db) (.getCanonicalPath dir)
          (nil? (.getParentFile dir)) start
          :else (recur (.getParentFile dir)))))))

(defn open
  "Open the harness DB for the project at (find-root root)."
  [root]
  (let [r (find-root root)]
    (h/new-harness {:path (str r "/.faraday/harness.db")})))

(defn- current-project [hd root]
  (or (h/project-by-root hd root)
      (throw (ex-info (str "no project registered for " root
                           "; run `faraday init` there first")
                      {}))))

(defn- ok [s] {:status :ok :exit 0 :stdout (str s) :stderr ""})
(defn- err [s] {:status :error :exit 1 :stdout "" :stderr (str s) :error (str s)})

(def ^:private tool-result-limit-atom
  "The live tool-result ceiling (characters), settable from config
  (:tool-result-limit) at chat setup. Defaults to clamp/default-limit so entry
  points that never load config still clamp. The ceiling is harness state, not
  calculus: faraday.calculus.clamp stays pure and takes the limit explicitly."
  (atom clamp/default-limit))

(defn set-tool-result-limit!
  "Set the live tool-result ceiling (characters); a floor of 1, falling back to
  clamp/default-limit for non-positive or non-numeric values."
  [n]
  (reset! tool-result-limit-atom (if (and (number? n) (pos? (long n))) (long n) clamp/default-limit))
  nil)

(defn tool-result-limit
  "The live tool-result ceiling in characters."
  []
  @tool-result-limit-atom)

(def ^:const stale-idle-days
  "An open/in_progress task idle at least this many days is flagged STALE in the
  board, so the model can move it without probing every task first."
  14)

(defn idle-days
  "Whole days since `instant-str` (an ISO-8601 Instant); nil when unparseable."
  [instant-str]
  (try
    (let [then (java.time.Instant/parse (str instant-str))
          now (java.time.Instant/now)]
      (long (Math/floor (/ (double (- (.toEpochMilli now) (.toEpochMilli then)))
                           86400000.0))))
    (catch Exception _ nil)))

(defn- task-line [t]
  (let [age (idle-days (:updated_at t))
        stale? (and age
                    (>= age stale-idle-days)
                    (contains? #{"open" "in_progress"} (:status t)))]
    (str (:id t) "  [" (:priority t) "]  (" (:status t) ") " (:title t)
         (when age (str "  · idle " age "d"))
         (when stale? "  [STALE]"))))

(defn- hook-line [hk]
  (str (:id hk) "  [" (:cell hk) "/" (:position hk) "] " (:kind hk)
       "  gate=" (:gate hk)
       (when-let [cmd (get-in hk [:how :command])]
         (str "  " (str/join " " cmd)))))

(def read-only-tools
  #{"read_page" "board" "cell_registry" "task_list" "task_show" "scope_list" "hook_list" "hooks_for" "sandbox_status" "read_file"
    "grep" "outline" "list_tools" "cells" "cell_show" "loop_get" "snapshot" "restore" "improvements" "improvement_show" "session_recall"})

(def validation-command-patterns
  #"(\btest\b|\bspec\b|screenshot|drive[-_]shots|ui[-_]test|jolt-ui-test|\blint\b|integration|functional|--test|-test\b|_test\b|/test|-M:shots)")

(defn validation-tool?
  "True when a tool invocation is validation work — tests, screenshots, linters,
  integration/functional runs — rather than productive editing. Validation
  stdout is buffered to a collapsible slab (and subject to the validation
  budget) instead of dripping live into the transcript's :eval stream, which is
  what clobbers the TUI when a shotter grinds through every view. Matched on the
  command/code text; a conservative first cut, tuned per project later." 
  [name args]
  (let [argv (or (:argv args) [])
        s (str (str/join " " (map str argv)) " " (or (:code args) ""))]
    (boolean (re-find validation-command-patterns s))))

(declare tool-specs)

(defn validate-tool-args
  "UC1 -- validate a raw tool :args map against the tool's :parameters JSON
  schema via faraday.mycelium/validate-cell-input. Returns nil when valid (or
  the tool has no schema), else the err run_shell shape describing the FIRST
  failure. The chat exec router calls this before dispatching a file tool, so
  a malformed read_file/edit_file/write_file/grep/outline call gets a
  structured error instead of a nil-deref on (:path args)."
  [name args]
  (when-let [params (some (fn [s] (when (= name (:name s)) (:parameters s))) tool-specs)]
    (let [check (fm/validate-cell-input params args)]
      (when-not (:ok check)
        (err (str "invalid args for " (pr-str name) ": " (pr-str (:error check))))))))

(defn dispatch
  "Run a chat tool. `hd` is the harness DB, `root` the project root, `pool-handle`
  the faraday pool handle (nil = pool tools unavailable), `name` the tool, and
  `args` the :args map. Returns the run_shell result plus :progress? (true when
  the tool advanced the goal, false for read-only tools or errors)."
  [hd root pool-handle name args]
  (let [base (or (validate-tool-args name args)
                 (try
    (case name
      "board"
      (let [p (current-project hd root)
            tasks (h/task-list hd (:id p))
            lines (mapcat
                   (fn [status]
                     (let [ts (filter #(= status (:status %)) tasks)]
                       (cons (str status " (" (count ts) ")")
                             (map #(str "  " (task-line %)) ts))))
                   ["open" "in_progress" "blocked" "backlog" "done" "cancelled"])]
        (ok (str "stale = open/in_progress idle >= " stale-idle-days "d (move them to backlog)\n"
                 (if (empty? lines) "(board empty)" (str/join "\n" lines)))))

      "task_list"
      (let [p (current-project hd root)
            ts (h/task-list hd (:id p) :status (:status args))]
        (ok (if (seq ts)
              (str/join "\n" (map task-line ts))
              (str "(no tasks" (when (:status args) (str " with status " (:status args))) ")"))))

      "task_add"
      (let [p (current-project hd root)
            sid (when-let [rel (:scope args)]
                  (when-let [s (h/scope-by-rel hd (:id p) rel)] (:id s)))
            t (h/task-add! hd {:project-id (:id p)
                               :scope-id sid
                               :title (:title args)
                               :body (:body args)
                               :priority (:priority args)})]
        (ok (str "added " (:id t))))

      "task_show"
      (let [t (h/task hd (:id args))]
        (if t (ok (pr-str t)) (err (str "no task " (:id args)))))

      "task_set_status"
      (let [t (h/task-set-status! hd (:id args) (:status args))]
        (if t (ok (str (:id t) " -> " (:status t)))
            (err (str "no task " (:id args)))))

      "task_set_body"
      (let [t (h/task-set-body! hd (:id args) (:body args))]
        (if t (ok (str (:id t) " body updated"))
            (err (str "no task " (:id args)))))

      "scope_list"
      (let [p (current-project hd root)
            ss (h/scope-list hd (:id p))]
        (ok (if (seq ss)
              (str/join "\n" (map #(str (:rel_path %) (when (= 1 (:is_root %)) "  (root)")) ss))
              "(no scopes)")))

      ;; the writ-grounded workflow tools (faraday.harness.workflow-tools)
      "workflow_list" (wt/tool-workflow-list root args)
      "workflow_show" (wt/tool-workflow-show root args)
      "workflow_run" (wt/tool-workflow-run hd root args)
      "workflow_drain" (wt/tool-workflow-drain hd root args)

      ;; the mycelium cell-registry tools (faraday.harness.mycelium-cells):
      ;; the bridge that lets a manifest's :cells resolve — register a
      ;; command/script/value cell live + persisted, list, unregister
      "cell_register" (mc/tool-cell-register root args)
      "cell_unregister" (mc/tool-cell-unregister root args)
      "cell_registry" (mc/tool-cell-registry root args)

      "hook_list"
      (let [p (current-project hd root)
            hks (h/hook-list hd (:id p))]
        (ok (if (seq hks)
              (str/join "\n" (map hook-line hks))
              "(no hooks)")))

      "hooks_for"
      (let [p (current-project hd root)
            hs (h/resolve-hooks hd (:id p) (or (:rel-path args) ""))]
        (ok (pr-str (select-keys hs [:scope :hooks-vector]))))

      "read_page"
      ;; the active projection's read_page handler (a closure over the
      ;; ephemeral pages + memo): page / batch / section / memo-span forms.
      ;; The ledger is never read here — the memo is the recovery index and
      ;; the pages are ephemeral (recomputable from the ledger).
      (let [p (projection/current)]
        (if-let [h (:handler p)]
          (let [r (h args)]
            (ok (str (:content r)
                     (when-let [np (:next-page r)]
                       (str "\n\nnext-page: " np)))))
          (err "read_page: no active projection — run the task with :projection :paginate")))

      "context_edit"
      ;; the active projection's context_edit handler (a closure over the
      ;; pages + the shared drop-state atom): drop / keep / recall / list.
      ;; The ledger is never touched; drops are lossless (recall verbatim).
      (let [p (projection/current)]
        (if-let [h (:edit-handler p)]
          (let [r (h args)]
            (ok (str (:content r)
                     (when-let [np (:next-page r)]
                       (str "\n\nnext-page: " np)))))
          (err "context_edit: no active projection — run the task with :projection :paginate")))

      (err (str "unknown tool " (pr-str name))))
    (catch Exception e
      (err (str (or (ex-message e) "tool failed"))))))]
    (let [res (clamp/clamp-result base (tool-result-limit))]
      (assoc res :progress? (and (= :ok (:status res))
                                 (not (contains? read-only-tools name)))))))

(defn- obj [props] {:type "object" :properties props})
(defn- req [props required] (assoc (obj props) :required (vec required)))

;; run_<lang> code-tool helpers live in faraday.ensemble (a leaf module both the
;; harness and thread depend on); re-export so callers keep tools/run-code-tool?.
(def run-code-tool? ensemble/run-code-tool?)
(def run-code-argv ensemble/run-code-argv)

;; -- structured file tools (read_file / edit_file / write_file) --------------
;; The chat router calls these host-side instead of forcing the model to build
;; sed/grep pipelines through run_shell. Each returns the run_shell result
;; shape plus :progress?.

(defn- file-path
  "Resolve a tool :path against the project root; a path starting with / is
  absolute and passes through."
  [root path]
  (let [p (str path)]
    (if (str/starts-with? p "/") p (str root "/" p))))

(defn- count-occurrences
  "Literal count of needle in hay (no regex), for edit_file uniqueness."
  [hay needle]
  (let [hay (str hay) needle (str needle)]
    (if (empty? needle)
      0
      (loop [i 0 n 0]
        (let [j (.indexOf hay needle i)]
          (if (neg? j) n (recur (+ j (count needle)) (inc n))))))))

(defn read-file
  "read_file: return the file at :path, or its 1-based inclusive [:start :end]
  line range (whole file when omitted). Read-only, so :progress? is false."
  [root args]
  (try
    (let [path (file-path root (:path args))
          f (java.io.File. path)]
      (if-not (.isFile f)
        (assoc (err (str "read_file: " path " does not exist")) :progress? false)
        (let [lines (vec (str/split-lines (slurp f)))
              n (count lines)
              start (if (nil? (:start args)) 1 (max 1 (long (:start args))))
              end (if (nil? (:end args)) n (min n (long (:end args))))]
          (if (> start end)
            (assoc (err (str "read_file: start " start " > end " end)) :progress? false)
            (assoc (ok (str/join "\n" (subvec lines (dec start) end))) :progress? false)))))
    (catch Exception e
      (assoc (err (str "read_file failed: " (or (ex-message e) "?"))) :progress? false))))

(defn- paren-repair-note
  "The clj-paren-repair hook, run in-process on every successful .clj/.cljc/
  .cljs/.edn edit (faraday.harness.paren/repair-file!). Returns a suffix for
  the tool result, or nil when the file is balanced or not Clojure source. A
  repair that still does not parse is reported as a warning so the model sees
  the broken file immediately instead of at the next require."
  [path]
  (when (paren/clj-file? path)
    (try
      (let [r (paren/repair-file! path)]
        (cond
          (and (:changed? r) (:parses? r))
          (str " | clj-paren-repair: " (:message r) " — file now parses")
          (:changed? r)
          (str " | clj-paren-repair WARNING: " (:message r)
               " but the file still does not parse — check the edit")
          (not (:parses? r))
          (str " | clj-paren-repair WARNING: " (:message r))
          :else nil))
      (catch Exception e
        (str " | clj-paren-repair: hook error " (or (ex-message e) "?"))))))

(defn edit-file
  "edit_file: replace the one exact occurrence of :old in the file at :path
  with :new. Errors when :old is absent or matches more than once."
  [root args]
  (try
    (let [path (file-path root (:path args))
          f (java.io.File. path)
          old (str (:old args))
          new (str (:new args))]
      (if-not (.isFile f)
        (assoc (err (str "edit_file: " path " does not exist")) :progress? false)
        (let [content (slurp f)
              n (count-occurrences content old)]
          (cond
            (zero? n) (assoc (err (str "edit_file: old text not found in " path)) :progress? false)
            (> n 1) (assoc (err (str "edit_file: old text matches " n " times — make it more specific")) :progress? false)
            :else (do (spit f (.replace content old new))
                      (assoc (ok (str "replaced 1 occurrence in " path
                                      (or (paren-repair-note path) "")))
                          :progress? true))))))
    (catch Exception e
      (assoc (err (str "edit_file failed: " (or (ex-message e) "?"))) :progress? false))))

(defn write-file
  "write_file: write :content to the file at :path, creating parent directories."
  [root args]
  (try
    (let [path (file-path root (:path args))
          f (java.io.File. path)
          content (str (:content args))]
      (when-let [parent (.getParentFile f)] (.mkdirs parent))
      (spit f content)
      (assoc (ok (str "wrote " (.length f) " bytes to " path
                      (or (paren-repair-note path) "")))
        :progress? true))
    (catch Exception e
      (assoc (err (str "write_file failed: " (or (ex-message e) "?"))) :progress? false))))

;; -- structured search/navigation tools (grep / outline) ---------------------
;; grep regex-searches the project tree and outline maps a file's top-level
;; forms to line ranges; both are read-only and return the run_shell shape.

(def ^:private skip-path-dirs
  [".git" ".faraday" "target" "node_modules" ".cpcache" ".scratch" "dist" "build"])

(defn- walk-files
  "Regular files under `dir` (recursive), skipping VCS/build/cache dirs; when
  `glob` is given (e.g. \"*.clj\") keep only files whose name matches it."
  [dir glob]
  (let [re (when glob
             (re-pattern (str "^" (str/replace (str/replace (str glob) "." "\\.") "*" ".*") "$")))
        files (->> (file-seq dir)
                   (filter #(.isFile ^java.io.File %))
                   (remove (fn [^java.io.File f]
                             (some #(str/includes? (.getPath f) (str "/" % "/"))
                                   skip-path-dirs))))]
    (if re
      (filter (fn [^java.io.File f] (boolean (re-find re (.getName f)))) files)
      files)))

(defn- rel-to
  "The path of `path` relative to `root` (falling back to the absolute path)."
  [root path]
  (let [r (.getCanonicalPath (java.io.File. (str root)))
        p (.getCanonicalPath (java.io.File. (str path)))]
    (if (str/starts-with? p r)
      (let [sub (subs p (count r))]
        (if (str/starts-with? sub "/") (subs sub 1) sub))
      p)))

(defn grep
  "grep: regex-search `:pattern` over the project (or a `:path`), returning
  `rel-path:line: text` for each match (with `:context` surrounding lines
  marked `line-`). Optional `:glob` (e.g. \"*.clj\"), `:ignore-case`, `:max`."
  [root args]
  (try
    (let [pattern (str (:pattern args))]
      (when (str/blank? pattern) (throw (ex-info "grep: :pattern is required" {})))
      (let [re (re-pattern (if (:ignore-case args) (str "(?i)" pattern) pattern))
            base (file-path root (:path args))
            target (java.io.File. base)
            ctx (or (:context args) 0)
            glob (:glob args)
            max-matches (or (:max args) 200)
            files (cond
                    (.isFile target) [target]
                    (.isDirectory target) (walk-files target glob)
                    :else (throw (ex-info (str "grep: " base " does not exist") {})))
            hits (loop [fs (seq files) acc []]
                   (if (or (empty? fs) (>= (count acc) max-matches))
                     acc
                     (let [f (first fs)
                           rel (rel-to root f)
                           lines (vec (str/split-lines (slurp f)))
                           idxs (keep-indexed (fn [i l] (when (re-find re l) i)) lines)]
                       (recur (rest fs)
                              (into acc (mapcat (fn [i]
                                                  (for [k (range (max 0 (- i ctx))
                                                                 (min (count lines) (+ i ctx 1)))]
                                                    (str rel ":" (inc k) (if (= k i) ":" "-") " " (nth lines k))))
                                                idxs))))))]
        (assoc (ok (str (count (distinct hits)) " matches in " (count files) " files\n"
                        (str/join "\n" (take max-matches (distinct hits)))))
               :progress? false)))
    (catch Exception e
      (let [msg (or (ex-message e) "?")
            fd? (clojure.string/includes? msg "Too many open files")]
        (assoc (err (str "grep failed: " msg
                         (when fd?
                           " — too many open files; narrow the search with :path or a more specific :glob")))
               :progress? false)))))

(defn outline
  "outline: the top-level forms of the file at `:path`, as `L..R  head  name`
  lines — the map the model reads before read_file of the exact range."
  [root args]
  (try
    (let [path (file-path root (:path args))
          f (java.io.File. path)]
      (if-not (.isFile f)
        (assoc (err (str "outline: " path " does not exist")) :progress? false)
        (let [forms (scan/outline-forms (slurp f))]
          (assoc (ok (str (count forms) " top-level forms in " (str (:path args)) "\n"
                          (str/join "\n" (map (fn [{:keys [start end head name]}]
                                                (format "%4d..%-4d %-10s %s" start end head (or name "")))
                                              forms))))
                 :progress? false))))
    (catch Exception e
      (assoc (err (str "outline failed: " (or (ex-message e) "?"))) :progress? false))))

(defn run-workflow
  "run_workflow: run a mycelium workflow from an EDN manifest over :input data.
  The manifest is {:cells {ref id} :pipeline [ref ...]} (D5) — each id a
  registered cell (defmethod mycelium.cell/cell-spec :id ...) in a loaded
  namespace; the pipeline's first entry must be the cell named :start. Cells are
  injected resources (D1), so the resource map here is {}. Bounded: a run past
  :timeout-ms (default 120s) reports :timeout instead of pinning the turn."
  [args]
  (try
    (let [manifest (:manifest args)
          input (or (:input args) {})
          timeout-ms (or (:timeout-ms args) wt/default-timeout-ms)]
      (when-not (and (map? manifest) (contains? manifest :cells))
        (throw (ex-info "run_workflow: :manifest must be {:cells {..} :pipeline [..]}" {})))
      (when-let [missing (seq (mc/missing-cell-ids manifest (mcell/list-cells)))]
        (throw (ex-info (str "run_workflow: cells not registered: " (pr-str missing)
                             " — a manifest's :cells resolve against the mycelium"
                             " registry; register handlers with cell_register")
                        {:missing missing})))
      (let [r (wt/run-bounded manifest {:input input :timeout-ms timeout-ms})]
        (if (= :timeout (:status r))
          (do (bus/publish! :workflow/run-finished
                            {:id (or (:id manifest) :run_workflow) :status :timeout})
              (assoc (err (:error r)) :progress? true))
          (let [res (:result r)]
            (bus/publish! :workflow/run-finished
                          {:id (or (:id manifest) :run_workflow)
                           :status (cond (:error res) :error
                                         (:mycelium/halt res) :halted
                                         :else :ok)
                           :result res})
            (assoc (ok (pr-str res)) :progress? true :result res)))))
    (catch Exception e
      (assoc (err (str "run_workflow failed: " (or (ex-message e) "?"))) :progress? true))))

(def tool-specs
  "The tools: name, one-line description, the prompt args shape, and the JSON
  schema for OpenAI-style native function calling."
  [{:name "run_shell"
    :desc "run a shell command in the sandbox (cwd = this project dir)"
    :args "{:argv [\"cmd\" \"arg\" ...]}"
    :parameters (req {:argv {:type "array" :items {:type "string"}}} ["argv"])}
   {:name "run_jolt"
    :desc "evaluate jolt (Clojure) code in the sandbox; returns what it prints"
    :args "{:code \"(println (range 5))\"}"
    :parameters (req {:code {:type "string"}} ["code"])}
   {:name "read_file"
    :desc "read a file, or a line range, from the project — use for targeted reads instead of sed -n"
    :args "{:path rel/or/abs :start 10 :end 30}"
    :parameters (req {:path {:type "string"} :start {:type "integer"} :end {:type "integer"}} ["path"])}
   {:name "edit_file"
    :desc "replace one exact string in a file with another — errors unless :old matches exactly once (prefer this over sed -i)"
    :args "{:path ... :old exact-existing-text :new replacement}"
    :parameters (req {:path {:type "string"} :old {:type "string"} :new {:type "string"}} ["path" "old" "new"])}
   {:name "write_file"
    :desc "write the whole file at :path with :content (creates parent dirs, overwrites)"
    :args "{:path ... :content ...}"
    :parameters (req {:path {:type "string"} :content {:type "string"}} ["path" "content"])}
   {:name "grep"
    :desc "regex-search the project (or :path) for :pattern, returning path:line: text — prefer over run_shell grep"
    :args "{:pattern regex :path rel/or/abs :glob \"*.clj\" :context 2 :ignore-case true :max 200}"
    :parameters (req {:pattern {:type "string"}
                      :path {:type "string"}
                      :glob {:type "string"}
                      :context {:type "integer"}
                      :ignore-case {:type "boolean"}
                      :max {:type "integer"}} ["pattern"])}
   {:name "outline"
    :desc "map a file's top-level forms to line ranges (L..R head name) — read this before read_file of a specific range"
    :args "{:path rel/or/abs}"
    :parameters (req {:path {:type "string"}} ["path"])}
   {:name "webfetch"
    :desc "fetch a URL over http/https — runs in the sandbox under the egress allow-list; use instead of curl/wget in run_shell"
    :args "{:url \"https://...\"}"
    :parameters (req {:url {:type "string"}} ["url"])}
   {:name "list_tools"
    :desc "list every available tool with its args shape"
    :args "{}"
    :parameters (obj {})}
   {:name "cells"
    :desc "list the standing Context cells (note lines) that ride every request"
    :args "{}"
    :parameters (obj {})}
   {:name "cell_add"
    :desc "add a standing Context cell: a one-line :note + the full :body text (survives restarts)"
    :args "{:note one-line-summary :body full-text}"
    :parameters (req {:note {:type "string"} :body {:type "string"}} ["note"])}
   {:name "cell_show"
    :desc "show one Context cell's full body by seq"
    :args "{:id 3}"
    :parameters (req {:id {:type "integer"}} ["id"])}
   {:name "cell_drop"
    :desc "drop Context cells by seq (keep the rest)"
    :args "{:ids [2 3]}"
    :parameters (req {:ids {:type "array" :items {:type "integer"}}} ["ids"])}
   {:name "cell_keep"
    :desc "keep only these Context cells by seq (drop the rest)"
    :args "{:ids [1 2]}"
    :parameters (req {:ids {:type "array" :items {:type "integer"}}} ["ids"])}
   {:name "loop_get"
    :desc "show the loop manifest (the editable working rules + turn budget)"
    :args "{}"
    :parameters (obj {})}
   {:name "loop_set"
    :desc "rewrite the editable loop surface: :rules [strings] and/or :turn-budget int"
    :args "{:rules [\"...\"] :turn-budget 96}"
    :parameters (obj {:rules {:type "array" :items {:type "string"}} :turn-budget {:type "integer"}})}
   {:name "sandbox_status"
    :desc "the sandbox microVM state: warm/cold, ip, and the egress allow-list (the tools actually run in this VM, so this — not pool_stats/vm_start — is the right thing to check)"
    :args "{}"
    :parameters (obj {})}
   {:name "sandbox_memory"
    :desc "the sandbox guest's memory. {:memory-mib N} re-boots it at N MiB: libkrun sets RAM at boot and cannot resize, so the current guest is terminated and a new one boots, losing its in-VM state. Bounds 256..8192 MiB by default, or sandbox.max_memory_mib if the operator raised it. Omit :memory-mib to report the current allocation instead of changing anything."
    :args "{:memory-mib 2048}"
    :parameters (obj {:memory-mib {:type "integer"}})}
   {:name "eval_self"
    :desc "evaluate a Clojure form in the running faraday harness itself — redefine faraday's own functions (hot-reload). Use it to fix the harness's behavior; use fully-qualified names like (defn faraday.harness.tools/foo ...)."
    :args "{:code \"(defn ...)\"}"
    :parameters (req {:code {:type "string"}} ["code"])}
   {:name "improvements"
    :desc "list the harness's learned improvement notes (summary + the commands/examples/reasons) — check these before re-deriving a past fix"
    :args "{}"
    :parameters (obj {})}
   {:name "improvement_show"
    :desc "show one improvement note in full: summary, problem, reason, pathway, commands, examples"
    :args "{:id \"...\"}"
    :parameters (req {:id {:type "string"}} ["id"])}
   {:name "session_recall"
    :desc "search the full session history (INCLUDING entries dropped by compaction), or expand a #N summary ref — the ledger keeps every turn, so recall can re-open what was folded away"
    :args "{:query \"egress dhcp\"} | {:ref \"#12\"} | {:recent 25}"
    :parameters (obj {:query {:type "string"} :ref {:type "string"} :page {:type "integer"} :recent {:type "integer"}})}
   {:name "board"
    :desc "kanban board grouped by status"
    :args "{}"
    :parameters (obj {})}
   {:name "task_list"
    :desc "list tasks, optionally filtered by status"
    :args "{:status \"open\"}"
    :parameters (obj {:status {:type "string"}})}
   {:name "task_add"
    :desc "add a task to the board"
    :args "{:title \"...\" :scope \"rel/path\" :body \"...\" :priority \"normal|high|low\"}"
    :parameters (req {:title {:type "string"}
                      :scope {:type "string"}
                      :body {:type "string"}
                      :priority {:type "string"}} ["title"])}
   {:name "task_show"
    :desc "show one task by id"
    :args "{:id \"faraday-...\"}"
    :parameters (req {:id {:type "string"}} ["id"])}
   {:name "task_set_status"
    :desc "move a task (open|in_progress|blocked|backlog|done|cancelled)"
    :args "{:id \"...\" :status \"in_progress\"}"
    :parameters (req {:id {:type "string"} :status {:type "string"}} ["id" "status"])}
   {:name "task_set_body"
    :desc "rewrite a task's body text in place (e.g. clear a stale blocker note)"
    :args "{:id \"...\" :body \"...\"}"
    :parameters (req {:id {:type "string"} :body {:type "string"}} ["id" "body"])}
   {:name "scope_list"
    :desc "list the project's folder scopes"
    :args "{}"
    :parameters (obj {})}
   {:name "hook_list"
    :desc "list guardrail hooks"
    :args "{}"
    :parameters (obj {})}
   {:name "hooks_for"
    :desc "resolve the hooks a scope path injects"
    :args "{:rel-path \"src/db\"}"
    :parameters (obj {:rel-path {:type "string"}})}
   {:name "snapshot"
    :desc "save this session's transcript + facts as a portable jolt image (.jimg)"
    :args "{}"
    :parameters (obj {})}
   {:name "restore"
    :desc "load a jolt image (.jimg) back into this session's transcript"
    :args "{:path \".faraday/session/snapshot.jimg\"}"
    :parameters (req {:path {:type "string"}} ["path"])}
   {:name "skills"
    :desc "list the loaded skills (scoped tools/*.clj bundles: tools + guidance + hooks)"
    :args "{}"
    :parameters (obj {})}
   {:name "load_skill"
    :desc "load a tools/*.clj file, registering its tools + hooks as new tools"
    :args "{:path \"tools/git-ops.clj\"}"
    :parameters (req {:path {:type "string"}} ["path"])}
   {:name "run_workflow"
    :desc "run a mycelium workflow: an EDN manifest {:cells {ref cell-id} :pipeline [ref..]} over :input data, invoking each cell's handler in pipeline order (first ref must be :start)"
    :args "{:manifest {:cells {:start :some/cell} :pipeline [:start]} :input {:x 1}}"
    :parameters (req {:manifest {:type "object"} :input {:type "object"}} ["manifest"])}
   {:name "read_page"
    :desc "read one page of the active context projection (page 0 = TOC) — works only while a :projection :paginate run is active"
    :args "{:page 3} | {:page 3 :batch 3} | {:section \"Security\"} | {:memo \"<key>\" :offset 0 :len 512}"
    :parameters (obj {:page {:type "integer"}
                      :batch {:type "integer"}
                      :section {:type "string"}
                      :memo {:type "string"}
                      :offset {:type "integer"}
                      :len {:type "integer"}})}

   {:name "context_edit"
    :desc "edit the active context projection's working set (needs :projection :paginate): {:op \"drop\" :pages [2 3]} removes settled pages, {:op \"keep\" :pages [...] } keeps only the listed pages, {:op \"recall\" :pages [...] } returns dropped pages verbatim, {:op \"list\"} shows active vs dropped"
    :args "{\"op\": \"drop\", \"pages\": [2,3]} | {:op \"keep\" :pages [0 1]} | {:op \"recall\" :pages [2]} | {:op \"list\"}"
    :parameters (obj {:op {:type "string"}
                      :page {:type "integer"}
                      :pages {:type "array" :items {:type "integer"}}})}])

(defn skill-tool-specs
  "The loaded skill tools as tool-spec maps (name/desc/args/parameters)."
  []
  (mapv #(select-keys % [:name :desc :args :parameters]) (skill/skill-tools)))

(defn cell-tool-specs
  "The loaded cell tools as tool-spec maps (name/desc/args/parameters) — the
  tools faraday.cells.loader registered from the store's enabled cells at
  boot."
  []
  (cell-loader/cell-tool-specs))

(defn all-tool-specs
  "The static tool-specs plus any loaded skill and cell tools."
  []
  (vec (concat tool-specs wt/workflow-tool-specs mc/cell-tool-specs
               (skill-tool-specs) (cell-tool-specs))))

(defn skill-exec
  "Run a loaded skill tool by name: (name args) -> the run_shell result shape."
  [name args]
  (when-let [t (skill/skill-tool name)]
    (assoc ((:exec t) args) :progress? true)))

(defn cell-exec
  "Run a loaded cell tool by name: (name args) -> the run_shell result shape,
  or nil when the name is not a loaded cell tool (so chat's dispatch falls
  through). A cell tool's own value is rendered as stdout; a throw becomes an
  error result, never a crash of the turn."
  [name args]
  (when-let [t (cell-loader/cell-tool name)]
    (try
      (assoc (ok (pr-str ((:exec t) args))) :progress? true)
      (catch Exception e
        (assoc (err (str "cell tool " name " failed: " (ex-message e)))
               :progress? true)))))

(defn load-skill-tool
  "load_skill: load a tools/*.clj file, registering its tools + hooks into the
  live harness. Returns the names of the skills it registered."
  [root args]
  (try
    (let [path (file-path root (:path args))]
      (if-not (.isFile (java.io.File. path))
        (assoc (err (str "load_skill: " path " does not exist")) :progress? false)
        (let [names (skill/load-skill path)
              _ (try
                  (when-let [hd (open root)]
                    (when-let [p (h/project-by-root hd root)]
                      (skill/register-skill-hooks! hd (:id p))))
                  (catch Exception _ nil))]
          (assoc (ok (str "loaded skill(s): " (str/join ", " names)
                         (when-let [hs (seq (skill/skill-hooks))]
                           (str " (+ " (count hs) " hook(s))")))
                 :progress? true)))))
    (catch Exception e
      (assoc (err (str "load_skill failed: " (or (ex-message e) "?"))) :progress? true))))

(defn skills-tool
  "skills: list the loaded skill bundles (name + guidance)."
  []
  (let [skills (skill/loaded-skills)]
    (assoc (ok (if (seq skills)
                 (str/join "\n" (map (fn [s] (str (:name s) " — " (:guidance s))) skills))
                 "(no skills loaded — load one with load_skill)"))
           :progress? false)))

(defn openai-tools
  "The OpenAI tools array (one {type function, function {name description
  parameters}} per tool) for native function calling."
  []
  (mapv (fn [{:keys [name desc parameters]}]
          {:type "function"
           :function {:name name :description desc :parameters parameters}})
        (all-tool-specs)))

(declare tool-prompt)

(defn list-tools
  "list_tools: return the tool catalog as a run_shell-shaped result, so the model
  can always enumerate its tools deterministically instead of recalling the prompt."
  []
  {:status :ok :exit 0 :stdout (tool-prompt) :stderr ""})

(defn tool-prompt
  "The tool list rendered into the agentic system prompt."
  []
  (str/join "\n"
            (map (fn [{:keys [name desc args]}]
                   (str "- " name " — " desc "\n    args: " args))
                 (all-tool-specs))))

(defn language-prompt
  "Guidance for the run_* code-eval tools, injected into the agentic system
  prompt so the model knows what to run, when, and where."
  []
  (str "Code evaluation:\n"
       "- run_jolt evaluates jolt (Clojure) code in the sandbox at the project root,\n"
       "  with deps from the project's deps.edn, and returns what the code prints.\n"
       "  Use it to run a form and read the value, verify a guess about the codebase,\n"
       "  or probe a namespace. Prefer run_jolt for evaluating Clojure; use run_shell\n"
       "  for edits, git, and everything else shell-shaped."))
