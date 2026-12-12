;; faraday.harness.composer — the chat's composer: an input line that wraps and
;; grows, up to :max-rows, then follows its tail.
;;
;; glimmer-tui's :entry is a single-line field by design — its :measure hard-codes
;; {:h 1} and its :paint draws `text/drop-cells shown start`, a horizontal window
;; that keeps the caret on screen by scrolling the beginning off the left. A long
;; draft therefore slides out of sight instead of wrapping.
;;
;; This registers a :composer tag that keeps every part of the entry it can and
;; replaces only the three that care about shape:
;;
;;   :measure  the wrapped row count, capped at :max-rows
;;   :paint    the visible rows — the caret's, and the tail past it
;;   :cursor   the caret's cell within those rows
;;
;; :init-state, :sync-state, :bindings, :key and :activate come straight from the
;; entry's spec, so the editing behaviour (readline keys, ctrl+arrow, kill ring)
;; is exactly the field it replaces — the value stays one flat string and the
;; caret stays one flat index; only the drawing changes.
;;
;; Two cautions, both honest:
;;
;; glimmer-tui measures bottom-up and never tells a widget the width it was given
;; (:measure sees props and state, not the rect), so the row count is computed
;; against :width-request, which the caller sets from the live terminal width.
;; And :paint re-wraps at the rect's real width and draws at most :h rect rows, so
;; an underestimated height shows the TAIL rather than cutting text off — the same
;; failure mode as a terminal running out of room, which is what "follow tail"
;; asks for anyway.
(ns faraday.harness.composer
  (:require [glimmer-tui.text :as text]
            [glimmer-tui.screen :as scr]
            [glimmer-tui.widget :as w]
            [glimmer-tui.widgets.entry :as entry]))

(def max-rows
  "How tall the composer grows before it follows its tail instead."
  5)

(defn wrap
  "The value as visual rows of at most `w` cells, wrapped on grapheme clusters so
  a wide character is never split. An empty value is one empty row."
  [v w]
  (let [w (max 1 (long w))
        cs (text/clusters (str v))]
    (if (empty? cs)
      [""]
      (loop [cs cs row [] width 0 rows []]
        (if (empty? cs)
          (conj rows (apply str row))
          (let [c (first cs)
                cw (text/cluster-width c)]
            (if (and (seq row) (> (+ width cw) w))
              (recur (next cs) [c] cw (conj rows (apply str row)))
              (recur (next cs) (conj row c) (+ width cw) rows))))))))

(defn caret-cell
  "The visual row and column of the caret at flat index `i` in a value wrapped to
  `w` cells: the row the caret's cell falls in, and its offset within that row."
  [v w i]
  (let [rows (wrap v w)
        before (text/width (subs (str v) 0 (max 0 (min i (count (str v))))))]
    (loop [rs (seq rows) r 0 used 0]
      (cond
        (nil? rs)
        ;; Caret is at or past the end of the last row: park it at that row's
        ;; width, not column 0. Without this the terminal cursor sticks to the
        ;; left edge whenever the caret is at the end of the draft — the common
        ;; case while typing.
        [(max 0 (dec (count rows)))
         (text/width (last rows))]
        :else
        (let [len (max 1 (text/width (nth rs 0)))]
          (if (< before (+ used len))
            [r (- before used)]
            (recur (next rs) (inc r) (+ used len))))))))

(defn visible
  "The rows to draw, and the first row's index: the caret's row and everything
  after it, capped at `n`, shifted back so the caret is always on screen. With
  the caret at the end of a long draft the window sits at the tail."
  [rows caret-row n]
  (let [rows (vec rows)
        total (count rows)
        shown (max 1 (min n total))
        start (max 0 (min (- total shown) caret-row))]
    [(subvec rows start (+ start shown)) start]))

(def composer-spec
  "The entry's spec with the three shape functions replaced. Everything about
  how the field EDITS is the entry's; only how it is drawn and where its caret
  lands differs."
  (-> entry/entry-spec
      (assoc
       :measure
       (fn [props state]
         (let [w (or (:width-request props) 20)
               rows (wrap (:value state) w)]
           {:w w :h (min max-rows (count rows))}))

       :paint
       (fn [screen rect props n ctx]
         (let [focused? (= (:id n) (:focus-id ctx))
               st (:state n)
               v (str (or (:value st) ""))
               ;; Use :width-request (same as :measure and :cursor) so the wrap
               ;; width agrees across all three shape functions.
               w (or (:width-request props) (:w rect) 20)
               rows (wrap v w)
               r (first (caret-cell v w (:cursor st)))
               [shown _] (visible rows r (:h rect))
               empty-hint (and (empty? v) (:placeholder props))
               lines (if empty-hint [(:placeholder props)] (mapv str shown))
               base (w/style props focused?)]
           (doseq [[i line] (map-indexed vector lines)]
             (scr/put! screen (:x rect) (+ (:y rect) i)
                       (text/pad line w)
                       (cond-> base empty-hint (assoc :dim true)
                                 (not focused?) (assoc :underline true))))))

       :cursor
       (fn [rect props st]
         ;; Use :width-request (same as :measure) so the caret row/col matches
         ;; the wrapped layout, not the rect width which can differ.
         (let [v (str (or (:value st) ""))
               w (or (:width-request props) (:w rect) 20)
               [r c] (caret-cell v w (:cursor st))]
           [(+ (:x rect) c) (+ (:y rect) r)])))))

(defn install!
  "Register :composer. Idempotent, like the library's own installs."
  []
  (w/register-widget! :composer composer-spec)
  nil)