(ns faraday.harness.paren
  "Delimiter repair for Clojure source files — the in-process core of
  clj-paren-repair. The harness hook that runs on every .clj/.cljc/.cljs/.edn
  edit: edit_file/write_file call repair-file! after a successful write, so a
  truncated or mis-paren'd file is caught at the edit seam instead of at the
  next require. Pure over its args (the file helpers are the only interop), so
  the loop can run it without a JVM or babashka."
  {:owner "allen-munsch" :license "EPL-2.0"}
  (:require [clojure.string :as str]))

(def clj-exts
  #{"clj" "cljc" "cljs" "edn"})

(defn clj-file?
  "True when the path's extension is a Clojure/EDN source file."
  [path]
  (let [p (str path)
        dot (str/last-index-of p ".")]
    (boolean (and dot (< dot (count p))
                   (contains? clj-exts (subs p (inc dot)))))))

(defn- scan-depth
  "Walk s tracking strings, char literals and line comments; return
  {:final-depth n :min-depth n}. Paren depth counts only outside
  strings/chars/comments, so a ( inside a string never moves the balance."
  [s]
  (loop [i 0 depth 0 min-depth 0 state :code]
    (if (>= i (count s))
      {:final-depth depth :min-depth min-depth}
      (let [c (nth s i)]
        (case state
          :code
          (cond
            (= c \") (recur (inc i) depth min-depth :str)
            (= c \\) (recur (+ i 2) depth min-depth :code)   ; char literal: skip the char
            (= c \;) (recur (inc i) depth min-depth :line)
            (= c \() (let [d (inc depth)]
                       (recur (inc i) d (min min-depth d) :code))
            (= c \)) (let [d (dec depth)]
                       (recur (inc i) d (min min-depth d) :code))
            :else (recur (inc i) depth min-depth :code))
          :str
          (cond
            (= c \\) (recur (+ i 2) depth min-depth :str)
            (= c \") (recur (inc i) depth min-depth :code)
            :else (recur (inc i) depth min-depth :str))
          :line
          (if (= c \newline)
            (recur (inc i) depth min-depth :code)
            (recur (inc i) depth min-depth :line)))))))

(defn repair
  "Return {:text s :fixed? bool :message msg}. When the source ends with more
  opens than closes (a truncated edit), append the missing closers. A source
  that closes more than it opens (min-depth < 0) is reported unrepairable
  rather than guessed at — removing a closer could silently re-nest a form."
  [s]
  (let [{:keys [final-depth min-depth]} (scan-depth s)]
    (cond
      (neg? min-depth)
      {:text s :fixed? false
       :message (str "unbalanced: " (- min-depth) " extra close paren(s) — not auto-repaired")}
      (pos? final-depth)
      (let [fixed (str s (apply str (repeat final-depth ")")))]
        {:text fixed :fixed? true
         :message (str "appended " final-depth " closing paren(s)")})
      :else
      {:text s :fixed? false :message "balanced"})))

(defn parses?
  "True when every top-level form in s reads cleanly (a delimiter-error probe
  that does not need the file to compile)."
  [s]
  (try
    (loop [r (java.io.StringReader. s)]
      (when-not (nil? (clojure.core/read r nil nil))
        (recur r)))
    true
    (catch Exception _ false)))

(defn repair-file!
  "Repair the file at path in place when its parens are unbalanced. Returns
  {:changed? bool :message msg :parses? bool}. Only ever appends closers;
  never rewrites existing text."
  [path]
  (let [s (slurp path)
        r (repair s)]
    (if (:fixed? r)
      (let [text (:text r)]
        (spit path text)
        {:changed? true :message (:message r) :parses? (parses? text)})
      {:changed? false :message (:message r) :parses? (parses? s)})))