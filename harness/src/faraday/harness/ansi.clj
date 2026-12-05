;; faraday.harness.ansi — the pure half of the PTY seam: strip ANSI CSI
;; escape sequences from a terminal byte string. Kept free of effects (no
;; throw, no interop) so writ can check it; faraday.harness.pty reuses it.
(ns faraday.harness.ansi
  (:require [clojure.string :as str]))

(def ^:private csi-re #"\u001b\[[0-9;?]*[A-Za-z]")

(defn strip-ansi
  "Strip ANSI CSI escape sequences (color, cursor, alternate-screen) from a
  terminal byte string, leaving the plain text."
  [s]
  (str/replace s csi-re ""))
