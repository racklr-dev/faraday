;; faraday.board.control-plane - M5 (nc-6973): the control-plane leaf, the
;; console's read surface beyond chat - the runs board, the sandbox list and
;; stats, and the settings - shaped the way the web app consumes them.
;;
;; Pure data-and-functions only - no Ring request, no IO, no host interop, and
;; no faraday.harness require (M0 broke the board -> harness edge). The
;; console adapter (faraday.console.control-plane) lifts read requests onto
;; this; the board ratom carries the live model (:runs :pool :image :egress
;; :notice, filled by the sampler), so the surface is derived, never stored.
;;
;; Each surface is a plain map the web app can consume directly: the runs
;; surface counts the rows and keeps them in order (newest first, the order
;; the board keeps them); the sandboxes surface carries the pool counts and
;; the sandbox rows; the settings surface carries the image, the default
;; egress and the last notice.
;;
;; Every surface function is total on any input (writ's :total): a board that
;; is not a usable map shapes empty surfaces, so a stray value never crashes
;; the console - the same defensive posture as the chat and composer leaves.
(ns faraday.board.control-plane)

;; ---- the surfaces ----------------------------------------------------------------

(defn runs-surface
  "The runs surface: {:count :runs}, the run rows in board order (newest
  first). A row that is not a map is dropped rather than shaped, so the
  surface is total on any board."
  [board]
  (let [runs (when (map? board) (:runs board))
        rows (when (sequential? runs) (keep (fn [r] (when (map? r) r)) runs))]
    {:count (count (or rows []))
     :runs (vec (or rows []))}))

(defn sandboxes-surface
  "The sandboxes surface: {:warm :total :snapshots :sandboxes} - the pool's
  counts and its sandbox rows. A pool that is not a map shapes zero counts
  and no sandboxes, so the surface is total on any board."
  [board]
  (let [pool (when (map? board) (:pool board))]
    {:warm (or (:warm pool) 0)
     :total (or (:total pool) 0)
     :snapshots (or (:snapshots pool) 0)
     :sandboxes (vec (keep (fn [s] (when (map? s) s)) (when (sequential? (:sandboxes pool)) (:sandboxes pool))))}))

(defn settings-surface
  "The settings surface: {:image :egress :notice} - the runtime image, the
  default egress's id, and the last board notice. The egress is the entry
  marked :default; none marked default shapes nil, so the surface is total on
  any board."
  [board]
  (let [egress (first (keep (fn [e] (when (and (map? e) (:default e)) e))
                            (when (sequential? (:egress board)) (:egress board))))]
    {:image (when (map? board) (:image board))
     :egress (:egress-id egress)
     :notice (when (map? board) (:notice board))}))

(defn surface
  "The whole control-plane surface: {:runs :sandboxes :settings}, the three
  surfaces shaped from one board. Total on any board (each surface normalises
  its own input)."
  [board]
  {:runs (runs-surface board)
   :sandboxes (sandboxes-surface board)
   :settings (settings-surface board)})
