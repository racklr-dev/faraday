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
  clipboard, `now` is the clock the double-click window rides.

  A left-button press anchors the mark and arms the drag — a second press on the
  same cell within the fork's double-click window selects the word under it — a
  motion extends the mark, and a release ends the drag and copies whatever is
  marked. Returns whether the event was claimed: the loop skips its own handling
  of a claimed event, so a claimed press is a mark, not a focus click."
  ([event] (handle-mouse! event (atom nil)))
  ([event sel-atom frame-lines copy! now]
   (when (left-button? event)
     (let [{:keys [x y action motion]} event
           lines (frame-lines)]
       (cond
         (and (= action :press) (not motion))
         (do (swap! sel-atom sel/press x y (now) lines) true)
         motion
         (do (swap! sel-atom sel/drag-to x y) true)
         (= action :release)
         (do (let [text (sel/selected-text @sel-atom lines)]
               (when (seq text) (copy! text)))
             (swap! sel-atom sel/release)
             true)
         :else false)))))

(defn selection-handler
  "An :on-mouse handler over a fresh selection atom, for ui/run's :on-mouse. The
  atom lives as long as the handler, so the mark survives across events."
  []
  (let [sel-atom (atom nil)]
    (fn [event] (handle-mouse! event sel-atom))))
