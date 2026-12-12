;; faraday.harness.splash-spec — the writ spec for the ported boot splash. The
;; invariants come from example-animation-for-splash-screen-startup.sh: the word
;; keeps its six-column letterforms, the bolt is deterministic and in bounds,
;; the ramps are 256-colour indices painted left-to-right, and the timeline runs
;; :dark -> :glow with every hold positive (the fast holds are why the app drives
;; the splash from its own clock instead of the 100ms spinner tick).
;; Run: cd harness && jolt run test/faraday/splash_spec.clj
(ns faraday.splash-spec
  (:require [faraday.harness.splash :as s]
            [glimmer-tui.widget :as w]
            [writ.spec :refer [spec ann law loop-spec]]))

(spec faraday.harness.splash {:require :tested})

(ann word-rows [-> (List String)])
(ann word-w [-> Int])
(ann bolt-channel [-> (List (Map Keyword Any))])

;; bolt-channel's single loop counts y from 0 up to the constant ch, so it
;; descends on (- ch y); the loop-spec certifies that measure.
(loop-spec bolt-channel [y prev acc seed start end]
  {:decreases [(- 12 y)]})
(ann ramp-color [Any Int -> Int])
(ann frame [Any Int Any Any -> (Map Keyword Any)])
(ann frame-at [Int -> (Map Keyword Any)])
(ann install! [-> Any])

(law word-is-seven-six-column-glyphs
  ;; 7 glyphs x 6 columns + 6 separators, as the script's ROW[ ] builds it
  (= 48 (s/word-w)))

(law word-rows-are-five-of-word-width
  (and (= s/h (count (s/word-rows)))
       (every? #(= (s/word-w) (count %)) (s/word-rows))))

(law the-A-keeps-its-apex
  ;; a grid that collapsed each glyph to one column loses this: it is the only
  ;; way to tell the A from the D
  (= " #### " (subs (nth (s/word-rows) 0) 7 13)))

(law bolt-covers-every-row-in-bounds
  (let [b (s/bolt-channel)]
    (and (= s/ch (count b))
         (every? #(<= 0 (:col %) (dec (s/word-w))) b)
         (every? #{0 1 2} (map :dir b))
         (some :branch b))))

(law the-strike-actually-moves
  (not= (s/frame-at 0) (s/frame-at 300)))

(law the-timeline-runs-dark-to-glow
  (and (>= (count s/timeline) 10)
       (= :dark (:phase (first s/timeline)))
       (= :glow (:phase (last s/timeline)))))

(law every-hold-is-positive
  ;; the fastest hold (18ms) is shorter than the old 100ms repaint tick
  (every? pos? (map :hold-ms s/timeline)))

(law ramps-are-256-indices-painted-across
  (let [dark (s/ramp-color :dark 0)
        cyan (s/ramp-color :bright (dec (s/word-w)))]
    (and (number? dark) (number? cyan) (not= dark cyan))))

(law the-flash-is-white-over-a-block
  ;; the bolt's own cell in the flash frame renders white (231) - the strike's
  ;; colour, whether it crosses a block or the empty channel
  (let [f (s/frame :hot 0 true true)
        bolt-col (:col (nth (s/bolt-channel) 8))]
    (= 231 (:fg (nth (nth (:rows f) 8) bolt-col)))))

(law frame-at-clamps-past-the-end
  ;; it plays once and settles, the way the script does
  (= (s/frame-at s/total-ms) (s/frame-at (* 10 s/total-ms))))

(law install-registers-the-splash-widget
  ;; install! puts :splash in the widget registry, idempotently
  (do
    (s/install!)
    (some? (w/spec-for :splash))))
