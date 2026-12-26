;; faraday.harness.thought - the thinking card as pure data. One model of what
;; the transcript shows while the model reasons and after it has answered: a
;; header row, then the folded tail of the thought. Pure (no host interop, no
;; widgets), so the folding is testable without a terminal and render only draws
;; the rows it is handed.
(ns faraday.harness.thought
  (:require [clojure.string :as str]
            [jolt.markdown.core :as md]))

(def tail-rows
  "How many wrapped rows of a thought show under its header: enough to follow
  the sentence it is on, not the minutes of it."
  4)

(defn header
  "The card's header row: a thought still arriving says so, a settled one does
  not (the answer has landed, the thought is part of the record)."
  [live?]
  (if live? "Thinking…" "Thought"))

(defn- chunk-word
  "Split one word into pieces of at most `cols` characters, so a long token
  cannot overflow the column."
  [w cols]
  (loop [s w out []]
    (if (<= (count s) cols)
      (conj out s)
      (recur (subs s cols) (conj out (subs s 0 cols))))))

(defn- wrap-line
  "Greedy word wrap of one line of thought to `cols` columns."
  [line cols]
  (let [cols (max 1 cols)]
    (loop [words (seq (str/split line #"\s+")) cur "" out []]
      (if-not (seq words)
        (conj out cur)
        (let [w (first words)]
          (cond
            (empty? cur)
            (if (> (count w) cols)
              (let [cs (chunk-word w cols)]
                (recur (next words) (peek cs) (into out (pop cs))))
              (recur (next words) w out))
            (<= (+ (count cur) 1 (count w)) cols)
            (recur (next words) (str cur " " w) out)
            :else
            (recur (next words) w (conj out cur))))))))

(defn rows
  "The folded rows of a thought: its last `tail-rows` wrapped rows, blank rows
  dropped. A short thought keeps every row it has."
  [text cols]
  (let [wrapped (mapcat #(wrap-line % (max 1 (int cols))) (str/split-lines (str text)))
        kept (remove str/blank? wrapped)]
    (vec (take-last tail-rows kept))))

(defn expand
  "The transcript with every carried thought seated as its own card ahead of the
  answer it belongs to: an assistant entry that kept its reasoning renders as a
  thought card plus the prose, everything else passes through untouched."
  [messages]
  (mapcat (fn [e]
            (if (seq (:thinking e))
              [{:role :thinking :text (:thinking e)} e]
              [e]))
          messages))

(def pane-rows
  "How many wrapped rows the live reasoning pane shows: more than the settled
  card's tail, so the stream is readable as it arrives."
  14)

(defn pane-segments
  "The live reasoning pane as render segments: a header row, then the last
  `pane-rows` markdown-parsed, reflowed rows of the thought so far. Pure, like
  segments, so the pane is testable without a terminal."
  [{:keys [text cols] :as _e}]
  (lazy-seq
   (cons {:t :line :role :thought :kind :thought-head :text "Reasoning · live"}
         (map (fn [line]
                {:t :line :role :thought :kind :thought-row
                 :text (md/spans-text line)
                 :spans line})
              (take-last pane-rows
                         (remove #(str/blank? (md/spans-text %))
                                 (md/wrap-spans (md/parse-inline (str text))
                                                (max 1 (int cols)))))))))

(defn segments
  "One thought as render segments: the header row, then the folded tail. The
  tail rows are markdown-parsed and reflowed, so inline **bold**/`code`/etc
  style inside the slab the same way the answer prose does. `live?` marks a
  thought still arriving; `cols` is the prose column width."
  [{:keys [text live? cols] :as _e}]
  (lazy-seq
   (cons {:t :line :role :thought :kind :thought-head :text (header live?)}
         (map (fn [line]
                {:t :line :role :thought :kind :thought-row
                 :text (md/spans-text line)
                 :spans line})
              (take-last tail-rows
                         (remove #(str/blank? (md/spans-text %))
                                 (md/wrap-spans (md/parse-inline (str text))
                                                (max 1 (int cols)))))))))
