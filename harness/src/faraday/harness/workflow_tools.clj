;; faraday.harness.workflow-tools — run_workflow-like tools grounded in writ.
;;
;; A workflow here is a WRIT BEHAVIOUR GRAPH superimposed on a mycelium
;; manifest: the graph is written in writ's notation ([[step {outcome
;; target}...] ...]), the manifest is projected from it through
;; faraday.harness.writ-mycelium's proven bridge, and tbd triangulates the
;; pair — the graph's structure is the spec, mycelium's validate-workflow is
;; the gate, and a run must agree with both. The taskboard-drain boilerplate is
;; such a workflow: poll -> work -> settle, where settle is the sole decision
;; point of the retry orchestration loop, and a round counter plus a retry
;; budget bound it so the loop always terminates.
;;
;; Everything stateful is a thin shell over pure decision fns (drain-plan,
;; settle-decision, poll-decision, bounded-run-result) so writ can state their
;; laws; the side-effecting cells only move data between the harness DB and
;; those fns.
(ns faraday.harness.workflow-tools
  (:require [faraday.harness :as h]
            [faraday.harness.writ-mycelium :as wm]
            [faraday.harness.mycelium-cells :as mc]
            [faraday.bus :as bus]
            [mycelium.core :as myc]
            [mycelium.cell :as cell]
            [mycelium.workflow :as wf]
            [clojure.string :as str]
            [clojure.java.io :as io]))

;; -- the pure decision core --------------------------------------------------
;; Pure over data maps, no I/O: writ states their laws, the cells below only
;; ferry data between the harness DB and these fns.

(defn drain-plan
  "PURE: pick the next task to work from `tasks`. Claim order: in_progress
  first (resume what was claimed), then by priority (high, normal, low), then
  by id so the order is deterministic. Returns the task map, or nil when no
  task is workable (none open/in_progress)."
  [tasks]
  (let [prio {"high" 0 "normal" 1 "low" 2}
        stat {"in_progress" 0 "open" 1}
        workable (filter (fn [t] (contains? #{"in_progress" "open"} (:status t))) tasks)]
    (when (seq workable)
      (first (sort-by (fn [t] [(get stat (:status t) 2) (get prio (:priority t) 1) (:id t)])
                      workable)))))

(defn settle-decision
  "PURE: after working a task, decide the loop's next move from its result.
  result is {:outcome :done|:blocked|:retry|:more :note str?}. :done/:more
  resolve the task (settle continues to the next), :blocked resolves it as
  blocked, :retry re-arms the same task up to :max-retries — a retry past the
  budget degrades to :blocked, so the retry orchestration loop always
  terminates. An unknown outcome continues (never hangs). Returns
  {:decision :continue|:blocked|:retry :note}."
  [result {:keys [max-retries retries] :or {max-retries 2 retries 0}}]
  (case (:outcome result)
    (:done :more) {:decision :continue :note (:note result)}
    :blocked {:decision :blocked :note (or (:note result) "blocked")}
    :retry (if (>= (inc retries) max-retries)
             {:decision :blocked :note (or (:note result) "retry budget spent")}
             {:decision :retry :note (:note result)})
    {:decision :continue :note (str "unknown outcome " (pr-str (:outcome result)))}))

(defn poll-decision
  "PURE: the poll step's move. With a task, work it; without one, either stop
  (:done — the board drained) or, when :allow-more and the round budget is not
  spent, add a task and keep going (:more — the add-more-tasks seam)."
  [task {:keys [allow-more round max-rounds] :or {allow-more true max-rounds 8}}]
  (cond
    task {:decision :work}
    (and allow-more (< round max-rounds)) {:decision :more}
    :else {:decision :done}))

;; -- the taskboard-drain workflow --------------------------------------------
;; A writ behaviour graph in writ's notation, superimposed as a mycelium
;; manifest. Every step returns exactly one of its graph's outcome labels, so
;; mycelium's dispatch always finds a target:
;;   poll     {:work work :more add-task :done end}
;;   add-task {:work poll}                 ;; adds a task (round+1), then polls
;;   work     {:next settle}               ;; runs work-fn, stashes :result
;;   settle   {:continue poll :retry work :blocked poll}
;; settle is the retry orchestration loop's decision point: :retry re-arms the
;; same task (bounded by :max-retries via settle-decision), :continue/:blocked
;; drop it and poll the next. The round counter bounds the add-task loop, so the
;; whole run always terminates.

(def graph
  "The taskboard-drain behaviour graph, in writ's notation."
  [[:poll {:work :work :more :add-task :done :end}]
   [:add-task {:work :poll}]
   [:work {:next :settle}]
   [:settle {:continue :poll :retry :work :blocked :poll}]])

(def entry :poll)

;; The steps, as writ-mycelium step-defs: each takes the data map and returns
;; [outcome value], the outcome one of that step's graph labels. The side
;; effects (DB reads/writes, task adds) are injected through :work-fn /
;; :add-fn / :mark-blocked-fn so the cells stay testable with fakes.
(defn steps
  [{:keys [work-fn add-fn mark-blocked-fn]
    :or {work-fn (fn [_] {:outcome :done})
         add-fn (fn [_] nil)
         mark-blocked-fn (fn [_ _] nil)}}]
  {:poll     {:fn (fn [d]
                    (let [t (drain-plan (:tasks d))]
                      [(if t :work
                         (if (and (:allow-more d true)
                                  (< (get d :round 0) (get d :max-rounds 8)))
                           :more :done))
                       {:task t}]))}
   :add-task {:fn (fn [d] (add-fn d) [:work {:round (inc (get d :round 0))}])}
   :work     {:fn (fn [d] [:next {:result (work-fn (:task d) d)}])}
   :settle   {:fn (fn [d]
                    (let [dec (settle-decision (:result d)
                                               {:max-retries (:max-retries d 2)
                                                :retries (get d :retries 0)})
                          drop (fn [tasks] (vec (remove #(= (:id %) (:id (:task d))) tasks)))]
                      (case (:decision dec)
                        :continue [:continue {:tasks (drop (:tasks d))}]
                        :blocked (do (mark-blocked-fn (:task d) dec)
                                     [:blocked {:tasks (drop (:tasks d))}])
                        :retry [:retry {:retries (inc (get d :retries 0))}])))}})

;; The manifest projected from the graph through the writ-mycelium bridge.
(defn manifest
  "The mycelium manifest for the taskboard-drain workflow, projected from the
  writ graph above. `step-defs` are the steps (see steps)."
  [step-defs]
  (wm/register! step-defs)
  (assoc (wm/manifest graph step-defs entry)
         :id :taskboard-drain
         :name "taskboard-drain"
         :description "work down the taskboard: poll -> work -> settle, retry loop bounded by rounds"))

;; -- bounded runs (the hang fix) ---------------------------------------------
;; run_workflow's old path dereffed mycelium's future with no timeout, so a
;; workflow whose loop never reached :end pinned the turn thread forever. The
;; bounded runner derefs with a timeout and reports :timeout instead of
;; hanging; the run keeps going in the background but the turn is never held.

(def default-timeout-ms
  "The default bounded-run timeout: a drain round is seconds, so 120s is
  generous; a run past it is reported :timeout, not waited on."
  120000)

(defn bounded-run-result
  "PURE: shape a bounded deref outcome. `val` is the deref'd value (::timeout
  when the timeout fired). Returns the run result shape the workflow tools
  report."
  [val]
  (if (= val ::timeout)
    {:status :timeout :exit 124
     :error "workflow run exceeded the timeout; it keeps running in the background"}
    {:status :ok :exit 0 :result val}))

(defn run-bounded
  "Run a manifest to a result, but never hold the caller forever: deref the
  run with a timeout (:timeout-ms, default default-timeout-ms). Returns
  {:status :ok|:timeout :result ...}."
  [manifest & {:keys [input timeout-ms]
               :or {timeout-ms default-timeout-ms input {}}}]
  (let [fut (myc/run-workflow-async manifest {} input)
        val (deref fut timeout-ms ::timeout)]
    (bounded-run-result val)))

;; -- the workflow store (the .faraday/workflows folder) ----------------------
;; Saved manifests are EDN, so they carry no dispatch predicates; the
;; boilerplates below are built fresh from their graph + steps each time.

(def boilerplates
  "Built-in workflows the tools engage by name, no saved manifest needed."
  {"taskboard-drain"
   {:description "work down the taskboard: poll -> work -> settle, retry loop bounded by rounds"
    :graph graph
    :manifest (fn [] (manifest (steps {})))}})

(defn workflows-dir [root] (str root "/.faraday/workflows"))

(defn list-workflows
  "The workflow manifests in root/.faraday/workflows, as {file name
  description}, sorted by file name."
  [root]
  (let [d (io/file (workflows-dir root))]
    (when (.isDirectory d)
      (->> (file-seq d)
           (filter #(.isFile %))
           (filter #(re-find #"\.edn$" (.getName %)))
           (map (fn [f]
                  (try
                    (let [m (read-string (slurp f))]
                      {:file (.getName f)
                       :name (or (:name m) (.getName f))
                       :description (:description m)})
                    (catch Exception _ nil))))
           (remove nil?)
           (sort-by :file)
           vec))))

(defn read-workflow
  "One workflow manifest by file name (with or without .edn), or nil."
  [root name]
  (let [d (io/file (workflows-dir root))]
    (when (.isDirectory d)
      (some (fn [f]
              (when (or (= (.getName f) (str name))
                        (= (.getName f) (str name ".edn")))
                (try (read-string (slurp f)) (catch Exception _ nil))))
            (file-seq d)))))

(defn save-workflow!
  "Write a manifest to root/.faraday/workflows/<name>.edn. Returns the path."
  [root name m]
  (let [d (io/file (workflows-dir root))]
    (.mkdirs d)
    (let [p (io/file d (str name ".edn"))]
      (spit p (pr-str m))
      (.getPath p))))

;; -- the graph gate: tbd triangulation ---------------------------------------
;; The graph's structure is writ's to check; the manifest's validity is
;; mycelium's. A workflow is sound only when both pass, so gate-workflow reports
;; the pair and the runner refuses a manifest that fails either. The graph check
;; is structural: every outcome target is a step or :end, and every step is
;; reachable from the entry.

(defn graph-errors
  "The structural errors of a writ behaviour graph: an outcome that targets
  neither a step nor :end, or a step the entry cannot reach. [] when sound."
  [g]
  (try
    (let [steps (set (map first g))
          entry-step (first (first g))
          successors (fn [s]
                       (keep (fn [[_o t]] (when (steps t) t))
                             (second (first (filter #(= s (first %)) g)))))
          reach (loop [seen #{entry-step}]
                  (let [grown (into seen (mapcat successors seen))]
                    (if (= grown seen) seen (recur grown))))]
      (vec (concat
            (for [[step outs] g, [_o t] outs
                  :when (and (not= t :end) (not (steps t)))]
              (str step " sends an outcome to " (pr-str t) ", which is neither a step nor :end"))
            (for [s steps :when (not (contains? reach s))]
              (str s " cannot be reached from the entry " (pr-str entry-step))))))
    (catch Exception e [(str "graph check failed: " (ex-message e))])))

(defn manifest-errors
  "The manifest's validation errors from mycelium's validate-workflow, or []
  when valid."
  [m]
  (try (let [v (wf/validate-workflow m)]
         (when (sequential? v) (vec v)))
       (catch Exception e [(.getMessage e)])))

(defn gate-workflow
  "The triangulation gate over a manifest. Returns {:ok bool :graph-errors
  [...] :manifest-errors [...]} — ok only when both are empty."
  [m]
  (let [g (:graph m)
        ge (graph-errors g)
        me (manifest-errors m)]
    {:ok (and (empty? ge) (empty? me))
     :graph-errors ge
     :manifest-errors me}))

;; -- the tool surface ---------------------------------------------------------
;; Each tool returns the run_shell result shape. The drain tool builds the
;; taskboard-drain manifest over the project's task board and runs it bounded.

(defn- ok [s] {:status :ok :exit 0 :stdout (str s) :stderr ""})
(defn- err [s] {:status :error :exit 1 :stdout "" :stderr (str s) :error (str s)})

(defn tool-workflow-list [root args]
  (let [ws (list-workflows root)
        bp (map (fn [[name b]] {:file (str name " (built-in)")
                                :name name
                                :description (:description b)})
                boilerplates)]
    (ok (if (or (seq ws) (seq bp))
          (str/join "\n" (map #(str (:file %) "  " (:name %) "  " (:description %))
                              (concat bp ws)))
          "(no workflows in .faraday/workflows)"))))

(defn tool-workflow-show [root args]
  (let [n (:name args)]
    (if-let [b (get boilerplates n)]
      (ok (pr-str {:name n :description (:description b)
                   :graph (:graph b)
                   :manifest ((:manifest b))}))
      (if-let [m (read-workflow root n)]
        (ok (pr-str m))
        (err (str "no workflow " (pr-str n)))))))

(defn tool-workflow-drain
  "Build the taskboard-drain manifest over the project's task board and run it
  bounded. By default this is a DRY run (:apply false) that reports what it
  would do without touching the board; :apply true marks worked tasks done and
  blocked tasks blocked, and (with :allow-more) seeds follow-up tasks. The work
  itself is a seam — wire a real work-fn to have the drain do actual work."
  [hd root args]
  (let [p (h/project-by-root hd root)]
    (if-not p
      (err "no project registered for this directory — run `faraday init` first")
      (let [apply? (boolean (:apply args))
            tasks (h/task-list hd (:id p))
            work-fn (fn [task d]
                      (when (and apply? task) (h/task-set-status! hd (:id task) "done"))
                      {:outcome :done
                       :note (str (when-not apply? "dry-run: ") "worked " (:id task))})
            add-fn (fn [d]
                     (when (and apply? (:allow-more d true))
                       (h/task-add! hd {:project-id (:id p)
                                        :title "drain: follow-up"
                                        :body "auto-added by taskboard-drain"
                                        :priority "normal"
                                        :dedup-key "drain-follow-up"})))
            mark-blocked-fn (fn [task dec]
                              (when (and apply? task)
                                (h/task-set-status! hd (:id task) "blocked")
                                (h/task-set-body! hd (:id task)
                                                  (str "blocked: " (:note dec "")))))
            step-defs (steps {:work-fn work-fn :add-fn add-fn :mark-blocked-fn mark-blocked-fn})
            m (manifest step-defs)
            gate (gate-workflow m)]
        (if-not (:ok gate)
          (err (str "taskboard-drain failed its gate: graph=" (pr-str (:graph-errors gate))
                    " manifest=" (pr-str (:manifest-errors gate))))
          (let [r (run-bounded m {:input {:tasks tasks :round 0
                                          :max-rounds (:max-rounds args 8)
                                          :max-retries (:max-retries args 2)
                                          :allow-more (:allow-more args true)}})]
            (bus/publish! :workflow/drain-finished {:status (:status r)})
            (if (= :ok (:status r))
              (ok (pr-str (select-keys (:result r) [:mycelium/trace :outcome])))
              (err (:error r)))))))))

(defn tool-workflow-run
  "Run a manifest bounded: :manifest inline, :name of a built-in boilerplate,
  or :name from the workflows folder. Never hangs the caller: a run past
  :timeout-ms reports :timeout. Wake path (sched-1-t4): when a harness DB (hd)
  and a workflow name are present, pending inbox messages addressed to that
  name are drained, marked :drained, and folded into the run's :input under
  :inbox — so a run wakes on the messages queued for it. When the bus is
  paused (bus/paused?), nothing drains: messages stay :pending, never lost, and
  fold in on the first run after resume. Empty inbox leaves the run unchanged."
  [hd root args]
  (let [n (:name args)
        bp (when n (get boilerplates n))
        m (or (:manifest args)
              (when bp ((:manifest bp)))
              (when n (read-workflow root n)))
        m (cond-> m (and bp (map? m)) (assoc :graph (:graph bp)))
        addr (let [id (or n (:name m) (:id m))]
               (cond (nil? id) nil (keyword? id) (name id) (symbol? id) (name id) :else (str id)))
        inbox-msgs (when (and hd addr (not (bus/paused?))) (h/inbox-drain-plan hd addr false))
        _ (when (seq inbox-msgs) (h/inbox-mark-drained! hd (mapv :id inbox-msgs)))
        input (cond-> (or (:input args) {}) (seq inbox-msgs) (assoc :inbox inbox-msgs))]
    (if-not (map? m)
      (err "workflow_run: :manifest or :name required")
      (let [missing (mc/missing-cell-ids m (cell/list-cells))]
        (if (seq missing)
          ;; the gate would fail with mycelium's bare "Cell X not found in
          ;; registry"; name the ids here and point at cell_register instead
          (err (str "workflow references unregistered cells: " (pr-str missing)
                    " — a manifest's :cells resolve against the mycelium"
                    " registry; register handlers with the cell_register tool"))
          (let [gate (gate-workflow m)]
            (if-not (:ok gate)
              (err (str "workflow failed its gate: graph=" (pr-str (:graph-errors gate))
                        " manifest=" (pr-str (:manifest-errors gate))))
              (let [r (run-bounded m {:input input
                                      :timeout-ms (or (:timeout-ms args) default-timeout-ms)})]
                (if (= :ok (:status r))
                  (ok (pr-str (select-keys (:result r) [:mycelium/trace :outcome])))
                  (err (:error r)))))))))))

;; -- the tool specs -----------------------------------------------------------
;; Shaped like tools.clj's tool-specs entries so the chat router can fold them
;; in without a second schema path.

(defn- obj [props] {:type "object" :properties props})
(defn- req [props required] (assoc (obj props) :required (vec required)))

(def workflow-tool-specs
  "The workflow tools, in the tools.clj tool-spec shape."
  [{:name "workflow_list"
    :desc "list the workflow manifests in .faraday/workflows"
    :args "{}"
    :parameters (obj {})}
   {:name "workflow_show"
    :desc "show one workflow manifest by name"
    :args "{:name \"taskboard-drain\"}"
    :parameters (req {:name {:type "string"}} ["name"])}
   {:name "workflow_run"
    :desc "run a workflow manifest (inline :manifest or :name from .faraday/workflows) bounded by :timeout-ms — never hangs the turn"
    :args "{:manifest {:cells {:start :some/cell} :pipeline [:start]} :input {:x 1} :timeout-ms 120000} | {:name \"taskboard-drain\"}"
    :parameters (obj {:manifest {:type "object"}
                      :name {:type "string"}
                      :input {:type "object"}
                      :timeout-ms {:type "integer"}})}
   {:name "workflow_drain"
    :desc "work down the taskboard: poll -> work -> settle with a bounded retry loop; DRY by default, :apply true moves the board"
    :args "{:apply true :max-rounds 8 :max-retries 2 :allow-more true}"
    :parameters (obj {:apply {:type "boolean"}
                      :max-rounds {:type "integer"}
                      :max-retries {:type "integer"}
                      :allow-more {:type "boolean"}})}])

(def workflow-tool-names
  "The tool names, for the guard's meta-tools set."
  #{"workflow_list" "workflow_show" "workflow_run" "workflow_drain"})

(defn dispatch-workflow-tool
  "Dispatch a workflow tool. `hd` the harness DB, `root` the project root,
  `name` the tool, `args` the :args map. Returns the run_shell result shape
  plus :progress?. nil when the name is not a workflow tool."
  [hd root name args]
  (case name
    "workflow_list" (assoc (tool-workflow-list root args) :progress? false)
    "workflow_show" (assoc (tool-workflow-show root args) :progress? false)
    "workflow_run" (assoc (tool-workflow-run hd root args) :progress? true)
    "workflow_drain" (assoc (tool-workflow-drain hd root args) :progress? true)
    nil))
