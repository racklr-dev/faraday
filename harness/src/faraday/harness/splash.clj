;; faraday.harness.splash — the boot splash: a lightning strike through a
;; gradient FARADAY, then a welcome line, played while faraday boots.
;;
;; Ported from example-animation-for-splash-screen-startup.sh: the same 5-row
;; block glyphs, the same six phase ramps painted left-to-right across the
;; word, the same bolt channel with its branches, and the same timeline. The
;; script's RANDOM becomes a fixed-seed walk, so every boot looks identical
;; and the tests can pin it. No ANSI escapes here — the widget paints via
;; scr/put! like every other widget, and the palette is xterm-256 indices,
;; which glimmer-tui's color/index takes directly.
(ns faraday.harness.splash
  (:require [glimmer-tui.widget :as w]
            [glimmer-tui.screen :as scr]))

;; ---------------------------------------------------------------- glyphs ---
;; 5-row block font, one glyph per 6 columns, from the shell script.
(def glyphs
  {\F ["######" "##    " "##### " "##    " "##    "]
   \A [" #### " "##  ##" "######" "##  ##" "##  ##"]
   \R ["##### " "##  ##" "##### " "## ## " "##  ##"]
   \D ["##### " "##  ##" "##  ##" "##  ##" "##### "]
   \Y ["##  ##" "##  ##" " #### " "  ##  " "  ##  "]})

(def word "FARADAY")
(def h 5)
(def top-pad 6)
(def bot-pad 1)
(def ch (+ top-pad h bot-pad))
(def block "\u2588")
;; 0 vertical, 1 leaning left, 2 leaning right — the script's BOLT_CHARS.
(def bolt-glyphs ["\u2502" "\u2571" "\u2572"])

(defn word-rows
  "The word as h strings of word-w columns, glyphs separated by one space —
  the script's ROW[ ], where '#' is the block character."
  []
  (let [cols (mapv #(get glyphs %) word)]
    (mapv (fn [r] (apply str (interpose " " (mapv #(nth % r) cols))))
          (range h))))

(defn word-w
  "Columns the word occupies: 7 glyphs x 6 plus 6 separators. A zero-arg fn so
  writ can sign it [-> Long] (a plain def is not a fn writ will ann)."
  []
  (count (first (word-rows))))

;; --------------------------------------------------------------- ramps ----
;; Per-phase 256-colour ramps, painted left-to-right across the word — the
;; script's RAMP table, verbatim.
(def ramps
  {:dark   [16 16 17 17 18 18 19]        ; barely there
   :dim    [17 18 19 20 26 27 33]        ; charging
   :hot    [195 231 231 231 231 231 195] ; strike flash
   :bright [33 39 45 51 87 123 159]      ; cool cyan, brightens rightward
   :warm   [25 32 39 45 51 87 123]       ; softer cyan
   :glow   [17 19 25 32 39 45 51]})      ; resting: deep blue -> cyan

(defn ramp-color
  "The ramp index for column c under phase p: the script's gi = c*(n-1)/(W-1).
  p is a phase keyword; an unknown phase falls back to :glow. The index is
  clamped to [0 n-1] so any column - even a negative one - stays in bounds."
  [p c]
  (let [r (get ramps p (get ramps :glow))
        n (count r)
        i (max 0 (min (dec n) (quot (* c (dec n)) (max 1 (dec (word-w))))))]
    (nth r i)))

;; ---------------------------------------------------------- bolt path -----
;; The script's make_bolt: a channel one column per row, drifting from a start
;; to an end, plus one short branch. RANDOM becomes a fixed-seed LCG.
(defn bolt-channel
  "A [ch] vector of {:col :dir :branch}. :dir indexes bolt-glyphs; :branch is
  an optional second column on that row, or nil. The fixed-seed LCG threads its
  state through a loop (no atom) so the fn stays pure for writ; the sequence of
  draws - and thus the bolt - is exactly the seeded script's."
  []
  (loop [y 0 prev nil acc []
         seed (+ (* 1103515245 (+ (* 1103515245 42) 12345)) 12345)
         start (+ (quot (word-w) 2) -3 (mod (quot (+ (* 1103515245 42) 12345) 65536) 7))
         end (+ (quot (word-w) 2) -3 (mod (quot seed 65536) 7))]
      (if (>= y 12) ; 12 = ch, the fixed channel height
        ;; one branch, as the script's 1-2 extras: a short run off the channel
        (let [s3 (+ (* 1103515245 seed) 12345)
              rb (mod (quot s3 65536) (- ch 4))
              by (max 1 (min (- ch 4) (inc rb)))
              s4 (+ (* 1103515245 s3) 12345)
              rd (mod (quot s4 65536) 2)
              bdir (if (zero? rd) 1 -1)
              s5 (+ (* 1103515245 s4) 12345)
              blen (inc (mod (quot s5 65536) 2))
              by-row (nth acc by)
              bx (+ (:col by-row) (* bdir blen))]
          (if (and (>= bx 0) (< bx (word-w)))
            (update acc by assoc :branch bx)
            acc))
        (let [t (quot (* y 100) (dec ch))
              base (+ start (quot (* (- end start) t) 100))
              s6 (+ (* 1103515245 seed) 12345)
              r6 (mod (quot s6 65536) 5)
              cur (max 0 (min (dec (word-w)) (+ base r6 -2)))
              dir (cond (nil? prev) 0
                        (= cur prev) 0
                        (> cur prev) 2
                        :else 1)]
          (recur (inc y) cur (conj acc {:col cur :dir dir :branch nil}) s6 start end)))))

;; --------------------------------------------------------------- frames ---
;; A frame is {:rows [[cell-or-nil ...]]} over ch rows x word-w columns.
;; A cell is {:ch "\u2588" :fg n} for a painted block or a bolt glyph.
(defn frame
  "One animation frame: {:rows [[cell-or-nil ...]]} over ch rows x word-w
  columns. `phase` picks the ramp, `up` how many bolt rows are lit, `all?`
  lights the whole channel, `bolt?` whether the bolt shows at all. Single
  arity so writ can read it as a value (a multi-arity fn it cannot resolve
  fails the spec load)."
  [phase up all? bolt?]
  (let [path (bolt-channel)
        rows (word-rows)]
    {:rows
     (mapv
      (fn [r]
        (let [step (nth path r)
              lit (and bolt? (or all? (<= r up)))
              wr (- r top-pad)
              word-row? (<= 0 wr (dec h))]
          (mapv
           (fn [c]
             (let [on-block (and word-row? (= \# (nth (nth rows wr) c)))
                   bg (ramp-color phase c)]
               (cond
                 (and lit (= c (:col step)))
                 (if on-block
                   {:ch block :fg 231}
                   {:ch (nth bolt-glyphs (:dir step)) :fg 231})
                 (and lit (= c (:branch step)))
                 (if on-block
                   {:ch block :fg 231}
                   {:ch (nth bolt-glyphs (:dir step)) :fg 39})
                 on-block {:ch block :fg bg}
                 :else nil)))
           (range (word-w)))))
      (range ch))}))

;; ------------------------------------------------------------- timeline ---
;; The script's animation, step for step: phase, how far the bolt has grown,
;; whether the whole channel is lit, whether it is visible, and the hold.
(def timeline
  [{:phase :dark   :up 0 :all? false :bolt? false :hold-ms 220}
   {:phase :dim    :up 0 :all? false :bolt? true  :hold-ms 18}
   {:phase :dim    :up 2 :all? false :bolt? true  :hold-ms 18}
   {:phase :dim    :up 4 :all? false :bolt? true  :hold-ms 18}
   {:phase :hot    :up 0 :all? true  :bolt? true  :hold-ms 38}
   {:phase :bright :up 0 :all? true  :bolt? true  :hold-ms 50}
   {:phase :warm   :up 0 :all? false :bolt? false :hold-ms 28}
   {:phase :hot    :up 0 :all? true  :bolt? true  :hold-ms 24}
   {:phase :bright :up 0 :all? false :bolt? false :hold-ms 24}
   {:phase :glow   :up 0 :all? false :bolt? false :hold-ms 35}
   {:phase :bright :up 0 :all? false :bolt? false :hold-ms 40}
   {:phase :warm   :up 0 :all? false :bolt? false :hold-ms 60}
   {:phase :glow   :up 0 :all? false :bolt? false :hold-ms 300}])

(def total-ms
  "How long the whole sequence takes."
  (reduce + (map :hold-ms timeline)))

(defn frame-at
  "The frame showing at elapsed milliseconds, clamped to the last: the
  animation plays once and settles, the way the script does."
  [ms]
  (let [idx (loop [i 0 left ms]
              (cond (>= i (count timeline)) (dec (count timeline))
                    (< left (get-in timeline [i :hold-ms])) i
                    :else (recur (inc i) (- left (get-in timeline [i :hold-ms])))))
        {:keys [phase up all? bolt?]} (nth timeline idx)]
    (frame phase up all? bolt?)))

;; ------------------------------------------------------------- welcome ----
(def welcome-lines
  "The welcome screen shown under the splash."
  ["faraday — the terminal work agent"
   ""
   "  type to steer · ctrl+x copy · ctrl+p/n recall · / commands"
   "  the board is the record: claim a task before you change anything"])

;; --------------------------------------------------------------- widget ---
;; Centre the strike block in the rect the app hands us, and the welcome lines
;; under it — the script centres on the terminal (LEFT/TOP from COLS/LINES).
(def splash-spec
  {:measure (fn [props _]
              {:w (or (:width-request props) (word-w))
               :h (or (:height-request props) (+ ch 1 (count welcome-lines)))})
   :paint
   (fn [screen rect props _ _]
     (let [{:keys [frame welcome?]} props
           rows (:rows frame)
           rw (:w rect)
           rh (:h rect)
           ox (:x rect)
           oy (:y rect)
           ;; centre the strike block in the rect we were given: the rect's own
           ;; origin matters, or the word lands left of the screen's centre by
           ;; whatever the container's padding is
           left (+ ox (max 0 (quot (- rw (word-w)) 2)))
           top (+ oy (max 0 (quot (- rh (count rows)) 2)))]
       (doseq [[r row] (map-indexed vector rows)
               [c cell] (map-indexed vector row)]
         (when cell
           (scr/put! screen (+ left c) (+ top r) (:ch cell) {:fg (:fg cell)})))
       (when welcome?
         (doseq [[i line] (map-indexed vector welcome-lines)]
           (let [x (+ ox (max 0 (quot (- rw (count line)) 2)))]
             (scr/put! screen x (+ top (count rows) 1 i) line {:fg 245}))))))})

(defn install!
  "Register :splash. Idempotent, like the library's own installs."
  []
  (w/register-widget! :splash splash-spec)
  nil)
