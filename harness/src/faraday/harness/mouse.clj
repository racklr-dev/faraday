;; faraday.harness.mouse — pointer selection for the console (UX-PLAN Phase 1.2).
;; The event loop's :on-mouse drives glimmer-tui.selection's state machine over
;; the composed frame; a release copies whatever is marked via OSC 52
;; (glimmer-tui.terminal/copy!, a no-op off a tty). The frame is read back
;; through the fork's frame lane (glimmer-tui.core/frame-lines), so a copy reads
;; exactly what the screen shows. The chat surface has no mouse-clickable
;; widgets, so left-button presses are claimed for the mark; wheel events are
;; left to the loop's own scrolling.
(ns faraday.harness.mouse
  (:require [glimmer-tui.core :as tui]
            [glimmer-tui.selection :as sel]
            [glimmer-tui.terminal :as term]))

(defn left-button?
  "Whether the event is a left-button mouse event — press, drag or release
  alike. Wheel and right/middle buttons are not selection gestures."
  [event]
  (and (= :mouse (:type event)) (= 0 (:button event))))

(defn handle-mouse!
  "Drive the selection state machine from one decoded mouse event. The IO seams
  are injectable so the gesture ladder is testable headlessly: `sel-atom` holds
  the selection, `frame-lines` answers the composed frame, `copy!` writes the
  clipboard, `now` is the clock the double-click window rides, and `control-at?`
  reports whether a cell is a focusable control the loop's click! owns.

  A left-button press anchors the mark and arms the drag — a second press on the
  same cell within the fork's double-click window selects the word under it — a
  motion extends the mark, and a release ends the drag and copies whatever is
  marked. Returns whether the event was claimed: the loop skips its own handling
  of a claimed event. A press over dead space is claimed and anchors the mark;
  a plain press over a control is left to the loop's click!, so selection never
  swallows a control click."
  ([event sel-atom frame-lines copy! now]
   (handle-mouse! event sel-atom frame-lines copy! now tui/control-at?))
  ([event sel-atom frame-lines copy! now control-at?]
   (when (left-button? event)
     (let [{:keys [x y action motion]} event
           lines (frame-lines)]
       (cond
         ;; A plain left press over a focusable control is the loop's: click!
         ;; focuses and activates it. Claiming it here would swallow clicks on
         ;; buttons and fold headers (tool-run expansion), so selection starts
         ;; only over dead space.
         (and (= action :press) (not motion))
         (if (control-at? x y)
           false
           (do (swap! sel-atom
                      (fn [s] (assoc (sel/press s x y (now) lines) :gesture? true)))
               true))
         ;; A drag or release belongs to selection only while a gesture this
         ;; handler started is live (:gesture?). A press over a control left no
         ;; gesture, so these stay unclaimed and cannot re-copy a stale mark.
         motion
         (if (:gesture? @sel-atom)
           (do (swap! sel-atom sel/drag-to x y) true)
           false)
         (= action :release)
         (if (:gesture? @sel-atom)
           (do (let [text (sel/selected-text @sel-atom lines)]
                 (when (seq text) (copy! text)))
               (swap! sel-atom (fn [s] (assoc (sel/release s) :gesture? false)))
               true)
           false)
         :else false)))))

(defn selection-handler
  "An :on-mouse handler over a fresh selection atom, for ui/run's :on-mouse. The
  atom lives as long as the handler, so the mark survives across events. The
  seams are the real ones: the frame is read from the fork's frame lane, the
  clipboard is OSC 52, and the clock is wall-clock millis — the double-click
  window rides real time, so two presses seconds apart are not a double.

  Every event also repaints the wash: the mark's spans go to
  tui/set-selection-spans!, which the render loop folds into every frame under
  the :selected tone. The mark is therefore VISIBLE while it is dragged — and,
  unlike a terminal's own selection, it survives the redraws the app makes while
  the agent is thinking or working, and stays after the release until the next
  press. That is the copy path that works mid-turn: drag, release, OSC 52
  copies, the highlight stays put."
  []
  (let [sel-atom (atom nil)]
    (fn [event]
      (let [claimed (handle-mouse! event sel-atom tui/frame-lines term/copy!
                                   (fn [] (System/currentTimeMillis)))]
        (let [s @sel-atom
              spans (when (and s (sel/selection? s))
                      (sel/mark-spans s (tui/frame-lines)))]
          (tui/set-selection-spans! (or spans [])))
        claimed))))

(defonce mouse-folded? (atom false))

(defn toggle-mouse-fold!
  "Fold mouse reporting off so the terminal's native drag-select and copy take
  over, or back on to resume the in-app selection; returns the new folded?
  state. The escape hatch for a terminal whose mouse reporting fights native
  selection (the fold sequences live in glimmer-tui.terminal)."
  []
  (let [folded? (swap! mouse-folded? not)]
    (term/set-mouse-tracking! (if folded? :off :on))
    folded?))
