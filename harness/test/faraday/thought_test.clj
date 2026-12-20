;; faraday-harness thought: the thinking card as pure data. The header, the
;; folded tail and the carry onto the answer are pinned here, so the transcript
;; cannot drift and render only draws the rows it is handed. Hermetic.
(ns faraday.thought-test
  (:require [faraday.harness.thought :as th]
            [faraday.harness.stream :as s]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(check "a thought still arriving says so" "Thinking…" (th/header true))
(check "a settled thought does not" "Thought" (th/header false))

(check "rows fold to the tail"
       ["three" "four" "five" "six"]
       (th/rows "one\ntwo\nthree\nfour\nfive\nsix" 40))
(check "a short thought keeps every row"
       ["one" "two"]
       (th/rows "one\ntwo" 40))
(check "blank rows drop out"
       ["one" "two"]
       (th/rows "one\n\n\ntwo" 40))
(check "a word wider than the column is broken, not spilled"
       ["abcd" "efgh"]
       (th/rows "abcdefgh" 4))
(check "words wrap at the column"
       ["aaa bbb" "ccc"]
       (th/rows "aaa bbb ccc" 7))

(let [segs (vec (th/segments {:text "one\ntwo\nthree\nfour\nfive\nsix"
                              :live? true :cols 40}))]
  (check "segments lead with the header" "Thinking…" (:text (nth segs 0)))
  (check "the folded tail is the last four rows"
         ["three" "four" "five" "six"]
         (map :text (rest segs)))
  (check "tail rows carry markdown spans" true (every? (fn [s] (:spans s)) (rest segs))))

(check "inline bold styles inside the slab"
       true
       (boolean
        (some (fn [s] (:strong (:style s)))
              (:spans (second (vec (th/segments {:text "**b**" :cols 40})))))))

(check "expand seats a carried thought ahead of its answer"
       [{:role :thinking :text "hm"} {:role :assistant :content "a" :thinking "hm"}]
       (th/expand [{:role :assistant :content "a" :thinking "hm"}]))
(check "expand leaves an entry without a thought alone"
       [{:role :assistant :content "a"}]
       (th/expand [{:role :assistant :content "a"}]))
(check "an empty transcript expands to nothing"
       []
       (th/expand []))

;; the live turn, end to end through the fold
(let [st (-> {:messages []}
             (s/fold-event (s/thinking-chunk "The user wants a greeting."))
             (s/fold-event (s/answer-chunk "Hi there"))
             (s/fold-event (s/completion "Hi there")))]
  (check "the finished thought rides onto the answer"
         [{:role :assistant :content "Hi there" :thinking "The user wants a greeting."}]
         (:messages st))
  (check "both live regions clear when the answer lands"
         [nil nil]
         [(:thinking st) (:answer st)])
  (check "the transcript then renders the thought as a card"
         true
         (boolean (some (fn [e] (= :thinking (:role e))) (th/expand (:messages st))))))

(let [segs (vec (th/pane-segments
                 {:text (apply str (interpose "\n" (map (fn [i] (str "row" i)) (range 30))))
                  :cols 40}))]
  (check "the live pane leads with its own header" "Reasoning · live" (:text (nth segs 0)))
  (check "the pane folds to pane-rows" th/pane-rows (count (rest segs)))
  (check "pane rows carry markdown spans" true (every? (fn [s] (:spans s)) (rest segs))))

(println "ALL THOUGHT TESTS PASSED")
