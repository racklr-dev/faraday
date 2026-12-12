;; faraday.mycelium.graph — a mycelium manifest as a graph, so a view can draw
;; the workflow instead of describing it.
;;
;; A mycelium manifest expresses its graph two ways, and both are the contract:
;;
;;   :pipeline [a b c]      the linear shorthand. Mycelium expands it into a
;;                          chain of consecutive pairs plus a final edge to
;;                          :end, with no :dispatches.
;;   :edges + :dispatches   the general form. An :edges entry is either a bare
;;                          target (the unconditional edge) or a map of
;;                          {label target} — :default being just another label.
;;                          A :dispatches entry is {cell [[label pred] ...]},
;;                          the predicate deciding which label an edge takes.
;;
;; :cells maps a cell name to either a registered cell id or a cell-def map
;; (:id :schema :requires). Both are read here.
;;
;; This namespace deliberately does NOT decide whether a manifest is valid — that
;; is mycelium's job (mycelium.workflow/validate-workflow, and pre-compile before
;; a run), and a second opinion here would only ever disagree. It reads the
;; manifest and draws it; a manifest mycelium refuses fails at the run, with
;; mycelium's own error.
(ns faraday.mycelium.graph)

(defn- expand-pipeline
  "Mycelium's own expansion of the :pipeline shorthand, mirrored exactly: a chain
   of consecutive pairs plus a final edge from the last cell to :end, and empty
   :dispatches. Mirroring matters — the graph the view draws must be the graph
   mycelium runs, not a plausible-looking stand-in."
  [manifest]
  (let [pipeline (:pipeline manifest)]
    (if-not (seq pipeline)
      manifest
      (let [pairs (partition 2 1 pipeline)
            edges (into {} (concat (map (fn [[from to]] [from to]) pairs)
                                   [[(last pipeline) :end]]))]
        (-> manifest (dissoc :pipeline) (assoc :edges edges :dispatches {}))))))

(defn- targets
  "One :edges entry as [[label target] ...]: a bare target is the unconditional
   edge (a nil label), a map is {label target} with :default among them — no
   special case, because :default is only a label mycelium happens to use."
  [v]
  (cond
    (nil? v) []
    (map? v) (mapv (fn [[k t]] [k t]) v)
    :else [[nil v]]))

(defn form
  "How a manifest expresses its graph: :pipeline (the shorthand), :edges (the
   general form), or :none when it declares neither. A structural fact, not a
   verdict — whether the manifest is VALID is mycelium's to say."
  [manifest]
  (cond
    (seq (:pipeline manifest)) :pipeline
    (seq (:edges manifest)) :edges
    :else :none))

(defn graph
  "A manifest as {:nodes [...] :edges [...]}. A node is {:name :cell :start?} —
   the cell's name in the workflow, the cell id it names, and whether it is the
   entry mycelium roots reachability at. An edge is {:from :label :to}, the label
   being the dispatch that takes it (nil for an unconditional edge).

   Total: a nil or non-map manifest is an empty graph, so a view can render the
   absence of a workflow rather than failing on one."
  [manifest]
  (let [m (expand-pipeline (when (map? manifest) manifest))
        cells (:cells m)
        nodes (mapv (fn [[name ref]]
                      {:name name
                       :cell (if (map? ref) (:id ref) ref)
                       :start? (= :start name)})
                    (when (map? cells) cells))
        edges (mapcat (fn [[from v]]
                        (mapv (fn [[label to]] {:from from :label label :to to})
                              (targets v)))
                      (when (map? (:edges m)) (:edges m)))]
    {:nodes nodes :edges edges}))

(defn line
  "A workflow's graph as one readable line per edge: `from --label--> to`, the
   label omitted when the edge is unconditional. What a terminal renders and the
   web view's text fallback uses; the web view draws the same edges as nodes."
  [manifest]
  (mapv (fn [{:keys [from label to]}]
          (str (name from)
               (if label (str " --" (name label) "--> ") (str " --> "))
               (name to)))
        (:edges (graph manifest))))
