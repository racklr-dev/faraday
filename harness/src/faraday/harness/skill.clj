;; faraday.harness.skill — scoped, convention-over-configuration skills.
;; A .skills/*.clj file declares a bundle (guidance + tools + hooks) with
;; defskill; resolve-skills walks up the tree from the working scope (nearest
;; .skills/ first), and load-skill loads a file so its tools join the toolbelt
;; and its hooks join the gate seam. No config: location is the convention.
(ns faraday.harness.skill
  (:require [clojure.string :as str]
            [clojure.java.io :as io]
            [faraday.harness :as h]))

(defonce ^:private registry (atom {}))

(defn register!
  "Register a skill bundle under :name; a later registration with the same
  name wins (the nearest scope overrides). Returns the name."
  [skill]
  (swap! registry assoc (:name skill) skill)
  (:name skill))

(defn defskill
  "The form a .skills/*.clj file uses to declare itself: a map of
  {:name :guidance? :tools [{:name :desc :args :parameters :exec}] :hooks [...]}."
  [skill]
  (register! skill))

(defn loaded-skills [] (vals @registry))

(defn skill-tools [] (mapcat :tools (loaded-skills)))

(defn skill-hooks [] (mapcat :hooks (loaded-skills)))

(defn skill-guidance [] (keep :guidance (loaded-skills)))

(defn skill-tool
  "The registered tool named `name`, or nil."
  [name]
  (some (fn [t] (when (= name (:name t)) t)) (skill-tools)))

;; -- walk-up resolution ------------------------------------------------------

(defn- walk-up
  "`dir` and each ancestor up to (and including) the root, nearest-first."
  [dir]
  (loop [d (.getCanonicalFile (io/file dir)) acc []]
    (if (nil? d)
      acc
      (recur (.getParentFile d) (conj acc (.getPath d))))))

(defn resolve-skills
  "The .skills/*.clj file paths from `start` up to the root, nearest-first, so
  a module's skill shadows the project's, which shadows the root's."
  [start]
  (->> (walk-up start)
       (mapcat (fn [d]
                 (let [sdir (io/file d ".skills")]
                   (when (.isDirectory sdir)
                     (->> (.listFiles sdir)
                          (filter #(str/ends-with? (.getName %) ".clj"))
                          (map #(.getPath %)))))))
       (vec)))

(defn load-skill
  "Load one .skills file (its top-level defskill forms register into the
  registry). Returns the names of the skills it registered."
  [path]
  (let [before (set (keys @registry))]
    (load-file path)
    (vec (remove before (keys @registry)))))

(defn load-bundle-for-tool
  "On-usage seam: if a .skills/ (tools/) bundle reachable from `start` provides
  tool `name`, load it (registering its tools+hooks) and return its path; else
  nil. Lets a tools/ bundle forge itself live on first use of one of its tools."
  [start name]
  (some (fn [p]
          (let [sk (try (let [before (set (map :name (loaded-skills)))]
                          (load-file p)
                          (first (remove #(contains? before (:name %)) (loaded-skills))))
                        (catch Exception _ nil))]
            (when (some #(= name (:name %)) (:tools sk)) p)))
        (resolve-skills start)))

(defn register-skill-hooks!
  "Register the loaded skills' :hooks into the hook store under project-id at
  the root scope, so resolve-hooks returns them and run-task! runs them (and
  records to hook_runs) through the normal gate seam. hook-add! is idempotent
  by content, so re-registering never duplicates."
  [hd project-id]
  (when-let [rs (some #(when (= 1 (:is_root %)) %) (h/scope-list hd project-id))]
    (mapv (fn [hk] (h/hook-add! hd (assoc hk :project-id project-id :scope-id (:id rs))))
          (skill-hooks))))
