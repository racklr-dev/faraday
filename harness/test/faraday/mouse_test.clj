;; faraday.mouse-test — the console's pointer-selection gesture ladder, driven
;; headlessly through handle-mouse!'s injectable seams (a fake frame, a clipboard
;; that records, a clock). Red spec/ for the Phase 1.2 selection wiring: the
;; contract is that a left-button press anchors the mark, a drag extends it, a
;; release copies what is marked via the clipboard seam, a double-click selects
;; the word under the pointer, and wheel / right-button events are not claimed.
;; Run: cd harness && jolt run test/faraday/mouse_test.clj
(ns faraday.mouse-test
  (:require [faraday.harness.mouse :as mouse]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; A three-row frame, the shape the fork's frame lane answers. Row 0:
;; "  the quick brown fox" — "quick" is columns 6-10, "brown" 12-16.
(def lines ["  the quick brown fox"
            "  jumps over the dog"
            "  lazy, then gone"])

(defn- rig
  "A selection atom, a clipboard that records every copy!, and a clock that
  ticks forward one millisecond per read — consecutive presses land inside the
  fork's 400ms double-click window."
  []
  (let [sel (atom nil)
        copied (atom [])
        clock (atom 1000)]
    {:sel sel
     :copied copied
     :drive (fn [event]
              (mouse/handle-mouse! event sel (constantly lines)
                                   #(swap! copied conj %)
                                   (fn [] (swap! clock inc))))}))

(defn- press [x y]   {:type :mouse :button 0 :action :press   :motion false :x x :y y})
(defn- drag [x y]    {:type :mouse :button 0 :action :press   :motion true  :x x :y y})
(defn- release [x y] {:type :mouse :button 0 :action :release :motion false :x x :y y})
(defn- wheel []      {:type :mouse :button nil :wheel :up :action :press :motion false :x 3 :y 1})
(defn- right-press [] {:type :mouse :button 2 :action :press :motion false :x 3 :y 1})

;; A drag-selection copies the marked text on release.
(let [r (rig)]
  ((:drive r) (press 6 0))
  ((:drive r) (drag 16 0))
  ((:drive r) (release 16 0))
  (check "drag-select copies the marked row text" ["quick brown"] @(:copied r)))

;; A single click marks nothing and copies nothing.
(let [r (rig)]
  ((:drive r) (press 6 0))
  ((:drive r) (release 6 0))
  (check "a single click copies nothing" [] @(:copied r)))

;; A double-click selects the word under the pointer.
(let [r (rig)]
  ((:drive r) (press 7 0))
  ((:drive r) (press 7 0))          ; the double, within the window
  ((:drive r) (release 7 0))
  (check "double-click copies the word" ["quick"] @(:copied r)))

;; Wheel and right-button events are not claimed and change nothing.
(let [r (rig)
      unclaimed-now (fn [] 2000)]
  (check "wheel is not claimed"
         nil (mouse/handle-mouse! (wheel) (:sel r) (constantly lines)
                                  #(swap! (:copied r) conj %) unclaimed-now))
  (check "right-button is not claimed"
         nil (mouse/handle-mouse! (right-press) (:sel r) (constantly lines)
                                  #(swap! (:copied r) conj %) unclaimed-now))
  (check "unclaimed events copy nothing" [] @(:copied r)))

;; An upward drag reads the same text as a downward one (reading order).
(let [r (rig)]
  ((:drive r) (press 16 0))
  ((:drive r) (drag 6 0))
  ((:drive r) (release 6 0))
  (check "an upward drag copies the same text" ["quick brown"] @(:copied r)))

;; The live :on-mouse handler constructs over the real seams and claims a left
;; press without faulting. Headless the frame lane is empty and the clipboard is
;; a no-op, so this proves the wiring — a regression guard against the handler
;; calling handle-mouse! with the wrong arity (it once did, and the live console
;; would have faulted on the first mouse event).
(let [h (mouse/selection-handler)]
  (check "the selection handler claims a left press"
         true
         (h {:type :mouse :button 0 :action :press :motion false :x 3 :y 1})))

;; The fold toggle flips the folded state and is safe off a tty (the emit is a
;; no-op there; the state machine is what is under test).
(reset! mouse/mouse-folded? false)
(check "the fold toggle flips folded and back"
       [true false]
       [(mouse/toggle-mouse-fold!) (mouse/toggle-mouse-fold!)])

;; -- a press over a control is the loop's, not selection's ----------------------
;; The fold headers (tool-run expansion) and buttons are focusable controls; the
;; loop's click! activates them. A selection handler that claimed every press
;; would swallow those clicks. With a control-at? seam that reports the cell as a
;; control, a plain press is left unclaimed; over dead space it still anchors.
(let [r (rig)
      drive-control (fn [event] (mouse/handle-mouse! event (:sel r)
                          (constantly lines) (fn [x] (swap! (:copied r) conj x))
                          (fn [] 0) (constantly true)))]
  (check "a press over a control is not claimed" false (drive-control (press 6 0)))
  (check "a control press leaves no mark" nil @(:sel r))
  ;; drag/release after an unclaimed control press: no gesture, so they stay
  ;; unclaimed and cannot re-copy a stale mark.
  (check "a drag after a control press is not claimed" false (drive-control (drag 16 0)))
  (check "a release after a control press is not claimed" false (drive-control (release 16 0)))
  (check "a control press copies nothing" [] @(:copied r)))

;; Dead space still anchors (control-at? false), so selection works there.
(let [r (rig)
      drive-dead (fn [event] (mouse/handle-mouse! event (:sel r)
                    (constantly lines) (fn [x] (swap! (:copied r) conj x))
                    (fn [] 0) (constantly false)))]
  (check "a press over dead space is claimed" true (drive-dead (press 6 0)))
  (check "dead-space drag copies on release"
         ["quick brown"]
         (do (drive-dead (drag 16 0)) (drive-dead (release 16 0)) @(:copied r))))

(println "ALL PASS mouse_test")
