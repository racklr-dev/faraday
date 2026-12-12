(ns faraday.cells.registry
  "The pure seams of the cell registry: manifest validation, index validation,
slug and cache naming, check predicates, and the update decision. Every fn here
is total - a function of its inputs alone, with no filesystem, no git, no clock
- so the writ laws (harness/test/faraday/cells_registry_spec.clj) pin the
registry's behaviour end to end. The impure namespaces lean on these:
faraday.cells validate-manifest! throws over manifest-problems,
faraday.cells.hub validates indexes, builds cache paths and decides updates
over these, and faraday.cells.install checks hooks and install options over
these."
  {:author "racklr"}
  (:require [clojure.string :as str]))

;; ---- manifest validation ------------------------------------------------------------

(defn manifest-problems
  "The problems with a manifest, as a vector of {:problem :data} maps: the
manifest is not a map (:not-a-map), :name or :version is missing
(:missing-key), or :provides is present but not a map (:provides-not-a-map).
Empty when the manifest is well-formed. Total on any input."
  [m]
  (cond
    (not (map? m)) [{:problem :not-a-map :data {:manifest m}}]
    :else (vec (remove nil?
                       [(when-not (:name m) {:problem :missing-key :data {:key :name}})
                        (when-not (:version m) {:problem :missing-key :data {:key :version}})
                        (when-let [p (:provides m)]
                          (when-not (map? p) {:problem :provides-not-a-map :data {:provides p}}))]))))

(defn manifest-valid?
  "True when a manifest carries no problems."
  [m]
  (empty? (manifest-problems m)))

;; ---- index validation ----------------------------------------------------------------

(defn entry-problems
  "The problems with one marketplace index entry: not a map (:not-a-map) or
:name, :git, or :commit missing (:missing-key). Empty when the entry is
well-formed. Total on any input."
  [e]
  (cond
    (not (map? e)) [{:problem :not-a-map :data {:entry e}}]
    :else (vec (remove nil?
                       (keep (fn [k]
                               (when-not (get e k) {:problem :missing-key :data {:key k}}))
                             [:name :git :commit])))))

(defn index-problems
  "The problems with a hub index: not a map (:not-a-map), :format is not 1
(:bad-format), :cells is not a vector (:bad-cells), or an entry carries
problems (:bad-entry, carrying the entry's own problems). Empty when the index
is well-formed. Total on any input."
  [idx]
  (cond
    (not (map? idx)) [{:problem :not-a-map :data {:index idx}}]
    (not= 1 (:format idx)) [{:problem :bad-format :data {:format (:format idx)}}]
    (not (vector? (:cells idx))) [{:problem :bad-cells :data {:cells (:cells idx)}}]
    :else (vec (keep (fn [e]
                       (let [ps (entry-problems e)]
                         (when (seq ps)
                           {:problem :bad-entry :data {:entry e :problems ps}})))
                     (:cells idx)))))

(defn index-valid?
  "True when an index carries no problems."
  [idx]
  (empty? (index-problems idx)))

;; ---- slug and cache naming -------------------------------------------------------------

(defn slug
  "A filesystem-safe slug for a source string: every run of characters outside
A-Za-z0-9._- collapses to a single dash. Total on any input."
  [src]
  (str/replace (str src) #"[^A-Za-z0-9._-]+" "-"))

(defn cache-file-name
  "The cache file name for a source: its slug with an .edn suffix."
  [src]
  (str (slug src) ".edn"))

;; ---- check predicates -------------------------------------------------------------------

(defn hook-ok?
  "True when a hook file name is one of git's shipped samples (*.sample)."
  [name]
  (boolean (str/ends-with? (str name) ".sample")))

(defn hooks-clean?
  "True when nothing in a collection of hook names is anything but a shipped
sample. A nil or stray input carries no hooks and reads clean."
  [names]
  (boolean (every? hook-ok? (when (sequential? names) names))))

(defn install-opts-problems
  "The problems with install! options: not a map (:not-a-map), or :git,
:commit, or :name missing or blank (:missing-opt, carrying the key). Empty when
the options are complete. Total on any input."
  [opts]
  (if-not (map? opts)
    [{:problem :not-a-map :data {:opts opts}}]
    (vec (remove nil?
                 (keep (fn [k]
                         (when (str/blank? (str (get opts k)))
                           {:problem :missing-opt :data {:key k}}))
                       [:git :commit :name])))))

;; ---- update decision ---------------------------------------------------------------------

(defn update-decision
  "Whether an installed pin should update: true only when the index offers an
available commit and it differs from the pinned one. Total on any input."
  [pinned available]
  (boolean (and (some? available) (not= pinned available))))
