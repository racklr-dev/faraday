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
            [clojure.string :as str]))

;; -- the manifest -------------------------------------------------------------

(defn manifest?
  "A mycelium manifest (D5): :cells maps refs to registered cell ids, :pipeline
  is a non-empty vector of those refs, and its first entry is :start — the cell
  a run enters at. Total: anything else is false, so a malformed manifest is
  refused here rather than failing inside mycelium."
  [m]
  (and (map? m)
       (map? (:cells m)) (seq (:cells m))
       (vector? (:pipeline m)) (seq (:pipeline m))
       (= :start (first (:pipeline m)))
       (every? (fn [r] (contains? (:cells m) r)) (:pipeline m))))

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
  "One file as a workflow entry, or nil when it does not read as EDN. :valid?
  says whether the manifest inside will actually run, so the view can mark a
  workflow that will not without guessing."
  [f root]
  (let [name (.getName ^java.io.File f)]
    (when (and (.isFile ^java.io.File f) (str/ends-with? name ".edn"))
      (let [id (subs name 0 (- (count name) 4))]
        (try
          (let [m (edn/read-string (slurp f))]
            (when (map? m)
              {:id id
               :name (or (:name m) id)
               :path (.getPath ^java.io.File f)
               :manifest m
               :paused? (.exists (io/file root (str id ".off")))
               :valid? (manifest? (:workflow m))}))
          (catch Throwable _ nil))))))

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
