;; faraday.mouse-integration-test — pointer selection end to end against the
;; REAL fork frame lane. A terminal-shaped screen (:lines a thunk, the frame
;; lane's shape) is fed through faraday's handle-mouse! with a capturing
;; clipboard: a single-row drag copies the marked word, a multi-row drag joins
;; the rows. This guards the frame-lines fix at the integration level — the
;; fork's app_test checks frame-lines calls :lines, mouse_test checks extraction
;; with a fake frame, but neither covers the real frame-lines feeding the real
;; selection. If frame-lines ever hands back the :lines fn uncalled again, the
;; selection's (count frame-lines) crashes and this test fails.
;; Run: cd harness && jolt run test/faraday/mouse_integration_test.clj
(ns faraday.mouse-integration-test
  (:require [faraday.harness.mouse :as mouse]
            [glimmer-tui.core :as tui]
            [glimmer-tui.widget :as w]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def frame ["  faraday chat  " "  ready  " "  type /help  "])
(def ncurses-shaped {:lines (fn [] frame)})

(let [root (w/node :window {})]
  (tui/attach! root ncurses-shaped)
  (let [sel-atom (atom nil)
        copied (atom nil)
        gesture (fn [ev] (mouse/handle-mouse! ev sel-atom tui/frame-lines
                                              #(reset! copied %) (fn [] 0)))
        ev (fn [b x y action motion]
             {:type :mouse :button b :x x :y y :action action :motion motion})]
    ;; the frame lane: frame-lines must CALL the :lines thunk, not hand back the fn.
    (check "frame-lines reads the terminal screen" frame (vec (tui/frame-lines)))
    ;; single-row drag copies the marked word.
    (gesture (ev 0 2 0 :press false))
    (gesture (ev 0 8 0 :press true))
    (gesture (ev 0 8 0 :release false))
    (check "single-row selection copies the marked text" "faraday" @copied)
    ;; multi-row drag joins the marked rows with newlines.
    (reset! sel-atom nil)
    (reset! copied nil)
    (gesture (ev 0 2 0 :press false))
    (gesture (ev 0 5 2 :press true))
    (gesture (ev 0 5 2 :release false))
    (check "multi-row selection joins the rows"
           "faraday chat\n  ready\n  type" @copied)))

;; The wash: the REAL selection-handler pushes the mark's spans to the render
;; loop (tui/set-selection-spans!), where render! folds them into EVERY frame
;; under the :selected tone — the highlight that survives the agent's repaints
;; while it is thinking or working, and stays after the release (OSC 52 has
;; already copied). A fresh press over dead space re-anchors and clears it.
(let [handler (mouse/selection-handler)
      ev2 (fn [b x y action motion]
            {:type :mouse :button b :x x :y y :action action :motion motion})]
  (handler (ev2 0 2 0 :press false))
  (handler (ev2 0 8 0 :press true))
  (check "the handler pushes the mark's spans to the render loop"
         [[0 2 8]] (vec (tui/selection-spans)))
  (handler (ev2 0 8 0 :release false))
  (check "the mark survives the release — the highlight stays put"
         [[0 2 8]] (vec (tui/selection-spans)))
  (handler (ev2 0 1 1 :press false))
  (check "a fresh press clears the wash until the next drag"
         [] (vec (tui/selection-spans))))

(println "ALL MOUSE INTEGRATION TESTS PASSED")
(shutdown-agents)
