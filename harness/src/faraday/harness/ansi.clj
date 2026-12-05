;; faraday.harness.ansi — the pure ANSI seam: strip-ansi removes CSI escape
;; sequences; style emits them (the symmetric inverse). Both are pure so writ
;; can check the round-trip. faraday.harness.pty re-exports strip-ansi.
(ns faraday.harness.ansi
  (:require [clojure.string :as str]))

(def ^:private csi-re #"\u001b\[[0-9;?]*[A-Za-z]")

(defn strip-ansi
  "Strip ANSI CSI escape sequences (color, cursor, alternate-screen) from a
  terminal byte string, leaving the plain text."
  [s]
  (str/replace s csi-re ""))

(def ^:private styles
  {:bold 1 :dim 2 :italic 3 :underline 4
   :black 30 :red 31 :green 32 :yellow 33 :blue 34 :magenta 35 :cyan 36 :white 37})

(def ^:private esc (char 27))

(defn style
  "Wrap s in the given ANSI styles (:bold, :red, ...), reset at the end.
  No styles (or an empty list) returns s unchanged."
  [s & style-kws]
  (let [codes (mapv styles style-kws)]
    (if (seq codes)
      (str esc "[" (str/join ";" codes) "m" s esc "[0m")
      s)))
