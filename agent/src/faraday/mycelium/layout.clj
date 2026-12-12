;; faraday.mycelium.layout — a workflow graph as positions, so a view can draw it
;; instead of listing it.
;;
;; The layout is the least a node-graph editor needs and nothing more: rank each
;; cell by how far it sits from the entry mycelium roots reachability at (:start),
;; then stack the cells of one rank down a column. Edges run left to right between
;; the columns, which is the shape a reader already knows from a DAG runner's graph
;; view — and it needs no solver, no force simulation and no randomness, so the
;; same workflow always draws the same way.
;;
;; Pure: a graph in, coordinates out. No IO, no interop, nothing to disagree with
;; mycelium about — this reads the graph faraday.mycelium.graph drew and places it.
(ns faraday.mycelium.layout)

(def cell-w
  "A cell card's width in user units."
  150)

(def cell-h
  "A cell card's height in user units."
  44)

(def col-gap
  "Space between two rank columns."
  70)

(def row-gap
  "Space between two cells in one column."
  26)

(def pad
  "Margin around the whole drawing."
  24)

(defn- rank-of
  "Each node's rank: 0 at the entry, else one past the deepest predecessor. A
   graph with a cycle would recurse forever, so a node already being ranked is
   treated as rank 0 and the walk stops — a cyclic manifest is mycelium's to
   reject, not this namespace's to hang on."
  [nodes edges]
  (let [preds (reduce (fn [acc {:keys [from to]}]
                        (update acc to (fnil conj []) from))
                      {} edges)]
    (loop [ranks {} waiting (mapv :name nodes) guard 0]
      (cond
        (empty? waiting) ranks
        (>= guard (* 4 (max 1 (count nodes)))) ranks   ; a cycle: stop, don't hang
        :else
        (let [n (first waiting)
              ps (get preds n [])]
          (if (every? #(contains? ranks %) ps)
            (recur (assoc ranks n (inc (apply max -1 (map ranks ps))))
                   (rest waiting) (inc guard))
            (recur ranks (conj (rest waiting) n) (inc guard))))))))

(defn layout
  "A graph as {:nodes [{:name :cell :x :y :rank}] :edges [{:from :to :label :path
  :x1 :y1 :x2 :y2}] :width :height}. Coordinates are in user units, origin top
  left, so a view can emit an SVG viewBox straight from it. A node with no
  position (an empty graph) yields a zero-size drawing rather than nothing."
  [graph]
  (let [{:keys [nodes edges]} graph
        ranks (rank-of nodes (vec edges))
        by-rank (group-by (fn [n] (get ranks (:name n) 0)) nodes)
        cols (apply max -1 (keys by-rank))
        placed (vec (for [r (range (inc cols))
                          :let [col (get by-rank r [])]
                          [i n] (map-indexed vector col)]
                      {:name (:name n) :cell (:cell n) :start? (:start? n)
                       :rank r
                       :x (+ pad (* r (+ cell-w col-gap)))
                       :y (+ pad (* i (+ cell-h row-gap)))}))
        pos (into {} (map (fn [p] [(:name p) p]) placed))
        w (+ pad cell-w (apply max pad (map (fn [p] (+ (:x p) cell-w)) placed)))
        h (+ pad cell-h (apply max pad (map (fn [p] (+ (:y p) cell-h)) placed)))]
    {:nodes placed
     ;; keep, not mapv: an edge to :end — a terminal mycelium uses that is not a
     ;; cell — has no place to point at, and a nil in the list would only make a
     ;; view draw nothing where it meant to draw a terminal
     :edges (keep (fn [{:keys [from to label]}]
                    (let [a (get pos from) b (get pos to)]
                      (when (and a b)
                        {:from from :to to :label label
                         ;; left edge of the target, right edge of the source: the
                         ;; direction a reader follows
                         :x1 (+ (:x a) cell-w) :y1 (+ (:y a) (/ cell-h 2))
                         :x2 (:x b) :y2 (+ (:y b) (/ cell-h 2))})))
                  edges)
     :width w :height h}))
