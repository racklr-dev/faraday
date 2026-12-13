;; faraday.mycelium.store — where workflows live, so the Workflows view has
;; something to manage.
;;
;; Airflow reads DAGs from a folder; Prefect reads flows from code and deploys
;; them. faraday's workflows are EDN manifests (D2: "an EDN manifest, dumped from
;; the live loop, compiled on the fly"), so the store is a folder of them: one
;; file per workflow, the filename the workflow's id. A workflow is data, so
;; managing one is reading, writing and pausing a file — no database, no daemon.
;;
;; Pausing uses the same .off marker faraday.cells uses for a disabled cell, so
;; the two stores behave alike: a paused workflow stays installed and simply is
;; not scheduled, and removing the marker brings it back.
;;
;; This lives in faraday-agent, not the harness, because the board and the console
;; both read it and neither may require the harness back (M0: board is a leaf).
(ns faraday.mycelium.store
  (:require [clojure.java.io :as io]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [faraday.mycelium.graph :as graph]))

;; -- the manifest -------------------------------------------------------------

(defn manifest?
  "Is this shaped like a mycelium manifest at all: a map with :cells, declaring
  its graph either as the :pipeline shorthand or as :edges. That is a structural
  reading, NOT a verdict — whether a manifest is VALID is mycelium's to decide
  (mycelium.workflow/validate-workflow, and pre-compile before a run), and a
  second opinion here would only ever disagree. The old version of this checked
  for :pipeline alone, which rejected every workflow expressed in mycelium's
  general :edges + :dispatches form."
  [m]
  (and (map? m)
       (map? (:cells m)) (seq (:cells m))
       (not= :none (graph/form m))))

;; -- the store ----------------------------------------------------------------

(defn store-root
  "The workflow store: `.faraday/workflows` under the nearest project root (the
  first directory at or above `dir` holding a .faraday), else
  `~/.faraday/workflows`. A project's workflows live with the project."
  ([] (store-root (or (not-empty (System/getenv "FARADAY_CWD"))
                      (System/getProperty "user.dir"))))
  ([dir]
   (let [project (loop [d (io/file (str dir))]
                   (cond
                     (nil? d) nil
                     (.isDirectory (io/file d ".faraday")) (.getPath d)
                     :else (recur (.getParentFile d))))]
     (str (or project (System/getProperty "user.home")) "/.faraday/workflows"))))

(defn- entry-of
  "One file as a workflow entry. A file that does not read as EDN is still an
  entry — with :error set — rather than vanishing: a workflow the store cannot
  read is a workflow the operator should see, not one silently dropped. (The
  commonest cause is a manifest carrying mycelium's dispatch predicates, which
  are functions and so are not EDN.)"
  [f root]
  (let [name (.getName ^java.io.File f)]
    (when (and (.isFile ^java.io.File f) (str/ends-with? name ".edn"))
      (let [id (subs name 0 (- (count name) 4))
            paused? (.exists (io/file root (str id ".off")))]
        (try
          (let [m (edn/read-string (slurp f))]
            (if (map? m)
              {:id id
               :name (or (:name m) id)
               :path (.getPath ^java.io.File f)
               :manifest m
               :paused? paused?
               :form (graph/form (:workflow m))
               :manifest? (manifest? (:workflow m))}
              {:id id :name id :path (.getPath ^java.io.File f)
               :paused? paused? :form :none :manifest? false
               :error "does not read as a map"}))
          (catch Throwable t
            {:id id :name id :path (.getPath ^java.io.File f)
             :paused? paused? :form :none :manifest? false
             :error (or (ex-message t) "unreadable")}))))))

(defn- status-of
  "The status mycelium's own CLI derives from a run result: an error wins, then
  a halt, then ok."
  [result]
  (cond
    (:error result) :error
    (:mycelium/halt result) :halted
    :else :ok))

(defn run->state
  "PURE: one mycelium run result -> the workflow-state
  faraday.mycelium/workflow-state->board projects into a :workflows row. This is
  the same projection faraday.harness.workflows uses; it lives here because the
  console drives a run too and may not require the harness. It reads a result's
  keys, not mycelium, so this namespace stays free of the library.

  :thread-id keys the row; :status is mycelium's reading; :pending-name is the
  cell the run stopped on — the halt's cell, else the last traced one; :turns
  counts the trace; :resume carries mycelium's resume state so a halted run can
  be continued; :last-decision carries the error when it failed. A nil result is
  a run that has been started but nothing has landed: :running."
  [manifest result thread-id]
  (if (nil? result)
    {:thread-id thread-id :manifest manifest :status :running
     :pending-name nil :turns 0 :resume nil :last-decision nil}
    (let [result (or result {})
          trace (vec (or (:mycelium/trace result) []))
          halt (:mycelium/halt result)
          stopped (or (:cell halt) (:cell-id (peek trace)))]
      {:thread-id thread-id
       :manifest manifest
       :status (status-of result)
       :pending-name stopped
       :turns (count trace)
       :resume (:mycelium/resume result)
       :last-decision (when-let [e (:error result)] {:error e})})))

(defn list-workflows
  "Every workflow in the store, sorted by id. A file that does not read as EDN
  is skipped rather than breaking the listing, so one bad file cannot hide the
  rest."
  ([] (list-workflows (store-root)))
  ([root]
   (let [d (io/file root)]
     (when (.isDirectory ^java.io.File d)
       (->> (seq (.listFiles ^java.io.File d))
            (keep #(entry-of % root))
            (sort-by :id)
            vec)))))

(defn load-workflow
  "One workflow's manifest by id, or nil when the store has no such workflow."
  ([id] (load-workflow (store-root) id))
  ([root id]
   (some (fn [w] (when (= (str id) (:id w)) (:manifest w))) (list-workflows root))))

(defn save-workflow!
  "Write a workflow to the store under `id`, creating the directory. The file is
  the manifest as EDN, so a save is immediately visible to the view and the
  store stays readable by hand."
  ([id manifest] (save-workflow! (store-root) id manifest))
  ([root id manifest]
   (let [d (io/file root)]
     (.mkdirs ^java.io.File d)
     (let [f (io/file d (str id ".edn"))]
       (spit f (pr-str manifest))
       (.getPath ^java.io.File f)))))

(defn set-paused!
  "Pause or resume a workflow by writing or removing its .off marker — the same
  idiom faraday.cells uses for a disabled cell. Returns the id."
  ([id paused?] (set-paused! (store-root) id paused?))
  ([root id paused?]
   (let [marker (io/file root (str id ".off"))]
     (if paused?
       (spit marker "")
       (when (.exists ^java.io.File marker) (io/delete-file marker)))
     id)))
