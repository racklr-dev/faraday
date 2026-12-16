;; faraday.calculus.mdmin — markdown minification + heading chunking.
;; The pure text half of context projection (faraday.agent.projection):
;; compress sheds whitespace redundancy — and, at :aggressive, duplicate
;; adjacent lines and filler phrases — without ever touching fenced code;
;; chunk splits a doc on ATX headings into token-bounded pages. Nothing here
;; writes to any store: the projection is a read-only, recomputable view over
;; the canonical ledger (the faraday invariant — project, don't rewrite).
(ns faraday.calculus.mdmin
  (:require [clojure.string :as str])
  ;; mdmin/chunk is the heading chunker, not clojure.core's ISeq chunk
  (:refer-clojure :exclude [chunk]))

(defn estimate-tokens
  "Cheap token estimate — chars/4 rounded up, the same rule as
  faraday.calculus.budget — floored at 1 so even empty text costs one."
  [s]
  (max 1 (long (Math/ceil (/ (double (count (str s))) 4.0)))))

(def ^:private fillers
  "Redundant discourse phrases :aggressive drops (case-insensitive,
  word-boundaried, replaced by nothing)."
  ["it should be noted that"
   "it is important to note that"
   "it is worth noting that"
   "in other words"
   "as a matter of fact"
   "needless to say"
   "at the end of the day"])

(defn- heading-line?
  "True for an ATX heading line (# .. ###### followed by whitespace)."
  [l]
  (boolean (re-find #"^#{1,6}\s" l)))

(defn- fence-line?
  "True for a fenced-code delimiter line (``` or ~~~ at the line start)."
  [l]
  (boolean (re-find #"^\s*(```|~~~)" l)))

(defn- strip-fillers
  "Remove the filler phrases from l case-insensitively at word boundaries,
  then tidy the whitespace the removals leave behind."
  [l]
  (let [s (reduce (fn [acc f]
                    (str/replace acc
                                 (re-pattern (str "(?i)\\b" (str/replace f " " "\\s+") "\\b"))
                                 ""))
                  l
                  fillers)]
    (-> s (str/replace #"[ \t]{2,}" " ") str/trimr)))

(defn- compress-line
  "One non-fenced line under strategy: trailing whitespace always goes;
  :aggressive also collapses inner runs and drops filler phrases."
  [l strategy]
  (let [s (str/trimr l)]
    (if (= :aggressive strategy)
      (-> s strip-fillers (str/replace #"[ \t]{2,}" " ") str/trim)
      s)))


(defn- compress-lines
  "Line-wise compress: fenced blocks pass through verbatim; outside them
  trailing whitespace goes, blank-line runs collapse to nothing at the edges
  and to one line between, and at :aggressive duplicate adjacent lines and
  filler phrases go too. The loop consumes the line vector by pop under a
  seq test, so every step is a structural descent."
  [lines strategy]
  (loop [^{:- (Vec String)} v (vec lines) fenced? false prev-blank? false acc []]
    (if (seq v)
      (let [l (first v)]
        (cond
          (fence-line? l)
          (recur (rest v) (not fenced?) false (conj acc l))

          fenced?
          (recur (rest v) fenced? false (conj acc l))

          :else
          (let [c (compress-line l strategy)
                blank? (str/blank? c)]
            (cond
              ;; blank runs collapse; leading blanks are dropped
              (and blank? (or prev-blank? (empty? acc)))
              (recur (rest v) fenced? true acc)

              ;; :aggressive drops a line duplicating the one just kept
              (and (= :aggressive strategy) (seq acc) (= c (peek acc)))
              (recur (rest v) fenced? false acc)

              :else
              (recur (rest v) fenced? blank? (conj acc c))))))
      acc)))


(defn compress
  "Compress markdown per opts {:text s :strategy :none|:mild|:aggressive}
  (default :mild). Fenced code blocks are never touched. :aggressive also
  drops duplicate adjacent lines and redundant filler phrases. Deterministic:
  the same text always compresses to the same output, so a projection built
  on it is recomputable from the ledger at any time."
  [{:keys [text strategy] :or {strategy :mild}}]
  (let [s (str text)]
    (if (= :none strategy)
      s
      (str/trim
       (str/join "\n"
                 (compress-lines (str/split-lines s)
                                 (if (= :aggressive strategy) :aggressive :mild)))))))


(defn- paragraphs
  "A section's lines as a vector of paragraph vectors: blank lines break
  paragraphs, every other line joins the current one."
  [lines]
  (vec (remove empty?
               (reduce (fn [acc l]
                         (if (str/blank? l)
                           (conj acc [])
                           (conj (pop acc) (conj (peek acc) l))))
                       [[]]
                       lines))))

(defn- sections
  "[(heading-or-nil {:ps paragraph-vector}) ..]: split on ATX heading lines;
  the text before the first heading carries heading nil. Empty sections are
  dropped. The loop consumes the line vector by rest under a seq test."
  [lines]
  (loop [^{:- (Vec String)} v (vec lines) cur {:heading nil :lines []} acc []]
    (if (seq v)
      (let [l (first v)]
        (if (heading-line? l)
          (recur (rest v) {:heading (str/trim l) :lines [l]} (conj acc cur))
          (recur (rest v) (update cur :lines conj l) acc)))
      (vec (remove (fn [sec] (empty? (:lines sec))) (conj acc cur))))))



(defn- pack-section
  "One section into <= max-tokens pages: greedy paragraph packing over the
  section's paragraph vector, with single-line overflow when one paragraph
  alone busts the budget. Every page keeps the section's heading so
  breadcrumbs stay truthful. The loop shrinks its own paragraphs parameter
  (a :decreases measure names it), so every step provably descends."
  [paragraphs max-tokens heading]
  {:decreases [(count paragraphs)]}
  (loop [paragraphs paragraphs cur [] cur-t 0 acc []]
    (if (seq paragraphs)
      (let [p (first paragraphs)
            p-text (str/join "\n" p)
            p-t (estimate-tokens p-text)]
        (cond
          ;; first paragraph of the page, within budget
          (and (zero? cur-t) (<= p-t max-tokens))
          (recur (rest paragraphs) [p-text] p-t acc)

          ;; one paragraph alone over budget: emit its first line, keep the
          ;; rest of the paragraph for the next page
          (and (zero? cur-t) (> p-t max-tokens))
          (recur (rest paragraphs) [(str (first p))] (estimate-tokens (str (first p)))
                 (conj acc {:heading heading
                            :text (first p)
                            :tokens (estimate-tokens (first p))}))

          ;; the paragraph fits alongside what is already packed
          (<= (+ cur-t 1 p-t) max-tokens)
          (recur (rest paragraphs) (conj cur p-text) (+ cur-t 1 p-t) acc)

          ;; otherwise close the page and start a new one with this paragraph
          :else
          (recur (rest paragraphs) [p-text] p-t
                 (conj acc {:heading heading
                            :text (str/join "\n\n" cur)
                            :tokens (estimate-tokens (str/join "\n\n" cur))}))))
      (vec (concat acc
                   (when (seq cur)
                     [{:heading heading
                       :text (str/join "\n\n" cur)
                       :tokens (estimate-tokens (str/join "\n\n" cur))}]))))))

(defn chunk
  "Split markdown into token-bounded pages per opts {:text s :max-tokens n}
  (default 600). Boundaries fall on ATX headings; a section over the budget
  splits on paragraphs, then lines — never mid-line. Returns
  [{:index i :heading h-or-nil :text s :tokens n} ..]; blank text chunks to
  []. The heading of a section is carried by every page it splits into, so
  breadcrumbs can name the section of any page."
  [{:keys [text max-tokens] :or {max-tokens 600}}]
  (let [s (str text)]
    (if (str/blank? s)
      []
      (mapv (fn [pg i] (assoc pg :index i))
            (mapcat (fn [sec]
                      (pack-section (paragraphs (:lines sec))
                                    max-tokens
                                    (:heading sec)))
                    (sections (str/split-lines s)))
            (range)))))
