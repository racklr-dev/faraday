;; faraday.harness.recall — session_recall, ported from kmet/pi: search the
;; live session INCLUDING entries dropped by compaction, and expand a
;; summary's #N refs. Compaction folds the transcript but the ledger keeps
;; every entry durably, so the agent can always re-open what was folded away.
(ns faraday.harness.recall
  (:require [clojure.string :as str]))

(def ^:private page-size 5)
(def ^:private cap-entries 50)
(def ^:private output-cap 51200)
(def ^:private clip-entry 4000)

(def ^:private stop-words
  #{"a" "an" "the" "is" "are" "was" "were" "be" "been" "being" "have" "has"
    "had" "do" "does" "did" "will" "would" "could" "should" "may" "might" "can"
    "shall" "of" "in" "to" "for" "with" "on" "at" "from" "by" "as" "into" "through"
    "during" "before" "after" "above" "below" "between" "out" "off" "over" "under"
    "again" "further" "then" "once" "here" "there" "when" "where" "why" "how" "all"
    "both" "each" "few" "more" "most" "other" "some" "such" "no" "nor" "not" "only"
    "own" "same" "so" "than" "too" "very" "just" "about" "it" "its" "that" "this"
    "what" "which" "who" "whom" "these" "those"})

(defn- clip [s n]
  (let [s (str s)]
    (if (<= (count s) n) s (str (subs s 0 (max 1 (- n 3))) "..."))))

(defn- entry-text
  "The searchable text of one transcript entry."
  [e]
  (cond
    (nil? e) ""
    (and (map? e) (string? (:content e))) (:content e)
    (and (map? e) (vector? (:content e)))
    (str/join "\n" (keep #(when (map? %) (or (:text %) (:content %))) (:content e)))
    (and (map? e) (:tool-calls e))
    (str/join "\n" (map (fn [tc] (str (:name tc) " " (pr-str (:arguments tc))))
                        (:tool-calls e)))
    (map? e) (pr-str (dissoc e :seq))
    :else (str e)))

(defn- render-entry
  "The compact recall row for one entry: an index, a role, and clipped text."
  [i e]
  (let [role (cond (map? e) (or (:role e) (some-> (get-in e [:payload :role])))
                   :else "entry")]
    (str "[" (inc i) "] " (name (or role :entry)) ": " (clip (entry-text e) clip-entry))))

(defn- score
  "Simple TF ranking over the query's terms (stop-words dropped)."
  [query text]
  (let [q (str/replace (str/lower-case (str query)) #"[^a-z0-9]+" " ")
        terms (->> (str/split q #" +")
                   (remove stop-words)
                   seq)]
    (if (empty? terms)
      0
      (let [hay (str/lower-case (str text))]
        (count (keep #(when (str/includes? hay %) %) terms))))))

(defn- expand-ref
  "Resolve one #N ref against entries (1-based over the full history)."
  [entries n]
  (if (and (integer? n) (<= 1 n (count entries)))
    (render-entry (dec n) (nth entries (dec n)))
    (str "#" n " — no such entry (history has " (count entries) ")")))

(defn- parse-ref
  "Parse a #N string to an integer, or nil."
  [s]
  (let [m (re-find #"#(\d+)" (str s))]
    (when m (Integer/parseInt (second m)))))

(defn- render-query
  "Paged search result text."
  [entries args]
  (let [page (max 1 (long (or (:page args) 1)))
        hits (->> (map-indexed vector entries)
                  (keep (fn [[i e]]
                          (let [s (score (:query args) (entry-text e))]
                            (when (pos? s) [s i e]))))
                  (sort-by (fn [[s i _]] [(- s) i]))
                  (take cap-entries)
                  vec)
        total (count hits)
        page-hits (subvec hits (min (* (dec page) page-size) total)
                          (min (* page page-size) total))]
    (str/join "\n"
              (concat [(str "matches " total
                           " (page " page " of "
                           (max 1 (long (Math/ceil (/ total page-size)))) ")")]
                      (map (fn [[_ i e]] (render-entry i e)) page-hits)
                      (when (> total (* page page-size))
                        ["more results exist — raise the page number arg"])))))

(defn- render-recent
  "The newest n entries, newest first."
  [entries args]
  (let [n (max 1 (min (long (or (:recent args) 25)) (count entries)))
        start (- (count entries) n)]
    (str/join "\n" (map (fn [[i e]] (render-entry (+ start i) e))
                         (map-indexed vector (subvec entries start))))))

(defn session-recall
  "The session_recall engine. entries is the thread's FULL ledger history
  (session/history, already compaction-immune). args: {:ref \"#12\"} expands one
  entry; {:query \"egress dhcp\" :page 1} is paged search; {:recent n} is the
  newest n (default 25). Returns a string clipped to 50 KB; never throws."
  [entries args]
  (let [entries (vec entries)]
    (try
      (clip (str/trimr
             (str
              (cond
                (:ref args) (if-let [n (parse-ref (:ref args))]
                              (expand-ref entries n)
                              (str "bad ref " (pr-str (:ref args)) " — use e.g. #12"))
                (:query args) (render-query entries args)
                :else (render-recent entries args))))
        output-cap)
      (catch Exception e
        (str "recall failed — " (or (ex-message e) "unknown"))))))
