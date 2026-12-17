;; One promotion seam shared by the TUI and the web console. Both surfaces used
;; to answer "what can I promote, and promote it" their own way; now they call
;; the same functions, so a cell clj or a workflow promoted from the console is
;; the same act as from the TUI.
(ns faraday.harness.promote
  "The promotion seam: what is promotable, and promoting it."
  (:require [faraday.harness.cells :as cells]
            [faraday.harness.workflows :as wf]))

(defn promotables
  "Everything promotable from either surface: cells (a cell is a promoted jolt
  clj, keyed by its seq) and the registered workflows. `mem` is the harness
  memory handle the cells live in."
  [mem]
  {:cells (mapv (fn [c] {:id (:seq c) :title (or (:note c) (str "cell " (:seq c)))})
                (cells/read-cells mem))
   :workflows (mapv (fn [[k _]] {:id (name k) :title (name k)}) wf/default-workflows)})

(defn promote!
  "Promote `id` of `kind`. A cell promotion returns the cell body to re-add (the
  cell is a promoted jolt clj); a workflow promotion reports its registered
  start cell. Returns {:status :ok ...} or {:status :error ...}."
  [mem kind id]
  (case kind
    :cells (let [c (first (filter #(= (str (:seq %)) (str id)) (cells/read-cells mem)))]
             (if c {:status :ok :kind :cells :id id :body (:body c)}
                 {:status :error :error (str "no cell " id)}))
    :workflows (let [w (get wf/default-workflows (keyword id))]
                 (if w {:status :ok :kind :workflows :id id
                        :start (get-in w [:cells :start])}
                   {:status :error :error (str "no workflow " id)}))
    {:status :error :error (str "cannot promote " kind)}))
