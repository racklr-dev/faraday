;; faraday.harness.scan — pure source scanning for the chat's file tools.
;; outline-ranges/outline-forms map a Clojure file's top-level forms to their
;; 1-based line ranges (so read_file can fetch exactly one form), and grep-lines
;; returns regex matches with line numbers. No IO here: text in, data out, so
;; writ can spec it and the file-walking glue in faraday.harness.tools stays a
;; thin shell over these.
(ns faraday.harness.scan
  (:require [clojure.string :as str]))

(def ^:private open-delims  #{\{ \[ \(})
(def ^:private close-delims #{\} \] \)})

(def ^:private ws-chars #{\space \tab \newline \return \formfeed})

(def ^:private def-heads
  "Heads whose second token is the name being defined (the outline :name)."
  #{"ns" "def" "defn" "defn-" "defmacro" "defmulti" "defmethod" "defonce"
    "defprotocol" "defrecord" "deftype" "definterface" "defstruct"})

(defn outline-ranges
  "Top-level `( ... )` forms of Clojure source `text`, as [{:start :end :open}]
  — 1-based inclusive line range plus the char index of the opening paren.
  Tolerates strings, line comments, char literals, regex literals and reader
  conditionals: none of them disturb the paren depth."
  [text]
  (loop [s text pos 0 line 1 depth 0
         mode :normal   ; :normal | :string | :char | :comment
         esc? false
         forms [] cur nil]
    (if (seq s)
      (let [c (first s)]
        (cond
          ;; newline advances the line counter; a line comment ends here
          (= c \newline)
          (recur (subs s 1) (inc pos) (inc line) depth
                 (if (= mode :comment) :normal mode) false forms cur)

          (= mode :comment)
          (recur (subs s 1) (inc pos) line depth :comment false forms cur)

          (= mode :string)
          (if esc?
            (recur (subs s 1) (inc pos) line depth :string false forms cur)
            (cond
              (= c \") (recur (subs s 1) (inc pos) line depth :normal false forms cur)
              (= c \\) (recur (subs s 1) (inc pos) line depth :string true  forms cur)
              :else     (recur (subs s 1) (inc pos) line depth :string false forms cur)))

          (= mode :char)
          (recur (subs s 1) (inc pos) line depth :normal false forms cur)

          (= c \;) (recur (subs s 1) (inc pos) line depth :comment false forms cur)
          (= c \") (recur (subs s 1) (inc pos) line depth :string  false forms cur)
          (= c \\) (recur (subs s 1) (inc pos) line depth :char    false forms cur)

          (contains? open-delims c)
          (if (and (= depth 0) (= c \())
            (recur (subs s 1) (inc pos) line 1 :normal false forms {:start line :open pos})
            (recur (subs s 1) (inc pos) line (inc depth) :normal false forms cur))

          (contains? close-delims c)
          (if (and (= depth 1) cur)
            (recur (subs s 1) (inc pos) line 0 :normal false
                   (conj forms (assoc cur :end line)) nil)
            (recur (subs s 1) (inc pos) line (max 0 (dec depth)) :normal false forms cur))

          :else
          (recur (subs s 1) (inc pos) line depth :normal false forms cur)))
      ;; end of input: close any still-open top-level form
      (if cur (conj forms (assoc cur :end line)) forms))))

(defn- token-end?
  [c]
  (or (nil? c) (contains? ws-chars c) (contains? open-delims c) (contains? close-delims c)
      (= c \;) (= c \")))

(defn- next-token
  "The next symbol token of `text` at index `i` (skipping whitespace), as
  [token after-idx], or nil when none remains before end-of-text."
  [text i]
  (let [suffix (subs text i)]
    (loop [s suffix offset 0]
      (if (seq s)
        (if (contains? ws-chars (first s))
          (recur (subs s 1) (inc offset))
          (loop [s2 s off offset]
            (if (seq s2)
              (if (token-end? (first s2))
                [(subs suffix offset off) (+ i off)]
                (recur (subs s2 1) (inc off)))
              [(subs suffix offset off) (+ i off)])))
        nil))))

(defn outline-forms
  "Top-level forms as [{:head :name :start :end}]: :head is the form's first
  symbol, :name the symbol it defines (for def/defn/defmacro/defrecord/ns/...)
  or nil for non-defining forms, and :start/:end the 1-based inclusive line
  range."
  [text]
  (mapv (fn [{:keys [start end open]}]
          (let [[head after-head] (next-token text (inc open))
                name (when head
                       (loop [i after-head]
                         (if-let [[tok ni] (next-token text i)]
                           (if (str/starts-with? tok "^")
                             (recur ni)
                             tok)
                           nil)))]
            {:head head
             :name (when (and head (contains? def-heads head)) name)
             :start start :end end}))
        (outline-ranges text)))

(defn grep-lines
  "Lines of `text` (1-based) where the regex `pattern` matches, as
  [{:line :text}] in source order."
  [text pattern]
  (let [re (re-pattern pattern)]
    (->> (str/split-lines text)
         (map-indexed (fn [i l] {:line (inc i) :text l}))
         (filter #(re-find re (:text %)))
         vec)))
