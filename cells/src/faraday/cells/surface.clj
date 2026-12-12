(ns faraday.cells.surface
  "The pure seams of the console's cells tab (nc-4730, M8): the marketplace
surface as data. browse-rows merges an index with the store into the rows the
cells tab renders, and the nodecode 'Default updated' compare flow lives here
too - each tracked file's old default vs local text, the cell-level :clean /
:drifted state, and the Keep mine / Take new resolution's action. Every fn is
total - no filesystem, no git, no clock - so writ can prove them
(harness/test/faraday/cells_surface_spec.clj). The impure side leans on these:
faraday.cells.hub's compare!/resolve-update! gather the texts and apply the
resolution, and faraday.console.handler's endpoints drive the tab."
  {:author "racklr"}
  (:require [faraday.cells.registry :as registry]))

;; ---- browse rows ------------------------------------------------------------------------------

(defn browse-rows
  "The cells tab's rows: every index entry and every installed cell, merged by
name and sorted by name. An index entry not installed reads :installed? false
with no pin; an installed cell absent from the index keeps its pin with
:available nil and :update? false - the update decision is the registry's
update-decision, the same one check-update runs. Each row is
{:name :description :version :installed? :enabled? :pinned :available :update?}.
Total on any input: stray index or store entries contribute nothing rather
than crashing the tab."
  [index installed]
  (let [idx (into {} (keep (fn [e] (when-let [n (:name e)] [n e])))
                  (when (sequential? index) index))
        st  (into {} (keep (fn [c] (when-let [n (:name c)] [n c])))
                  (when (sequential? installed) installed))]
    (->> (into (sorted-set) (concat (keys idx) (keys st)))
         (mapv (fn [n]
                 (let [e (get idx n)
                       c (get st n)]
                   {:name n
                    :description (or (:description e) (:description c))
                    :version (:version c)
                    :installed? (some? c)
                    :enabled? (boolean (:enabled? c))
                    :pinned (:sha c)
                    :available (:commit e)
                    :update? (registry/update-decision (:sha c) (:commit e))}))))))

;; ---- the Default-updated compare flow ----------------------------------------------------------

(defn file-drift?
  "Whether one file's local text differs from its default text. A missing text
reads as empty, so a file the default does not carry - or deleted locally -
drifts against any text the other side does carry. Total."
  [{:keys [default local]}]
  (not= (or default "") (or local "")))

(defn comparison-state
  "The compare flow's state for one cell: :up-to-date when the index offers no
available commit or it equals the pinned one - nothing to resolve; :drifted
when an update is available and any file's local text differs from its
default - the Keep mine / Take new question; else :clean - the update is safe
to take. :files is [{:path :default :local}] (compare! adds :new per file).
Total on any input."
  [{:keys [pinned available files]}]
  (cond
    (or (nil? available) (= pinned available)) :up-to-date
    (some file-drift? (when (sequential? files) files)) :drifted
    :else :clean))

(defn resolution-problems
  "The problems with a resolution: :keep-mine and :take-new are the only two;
anything else is :bad-resolution, carrying the resolution. Empty when the
resolution is valid. Total on any input."
  [resolution]
  (if (contains? #{:keep-mine :take-new} resolution)
    []
    [{:problem :bad-resolution :data {:resolution resolution}}]))

(defn resolve-update
  "The resolution's action over a comparison: :keep-mine stays at the pinned
commit - the local text stands, the cell is left alone; :take-new checks out
the available commit - the new default text replaces the local - and is no-
action when the index offers nothing new to take. An invalid resolution, or a
nothing-to-take cell, takes no action. Returns {:action :stay|:checkout :commit
c} for stay/checkout, {:action :none} otherwise. Total on any input."
  [{:keys [resolution pinned available]}]
  (case resolution
    :keep-mine {:action :stay :commit pinned}
    :take-new (if (and (some? available) (not= pinned available))
                {:action :checkout :commit available}
                {:action :none})
    {:action :none}))
