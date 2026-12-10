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

(println "ALL PASS mouse_test")
