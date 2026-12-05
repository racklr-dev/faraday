;; faraday.harness.pty — a headless PTY seam. Spawn a child process on a
;; pseudo-terminal (jolt.pty's PRIMARY/SECONDARY pair) so terminal programs
;; can be driven without a real TTY: read the primary for the child's screen
;; bytes, write the primary to send keystrokes. strip-ansi is the pure half
;; (writ-checked); spawn!/read/write/close! are the effectful half.
(ns faraday.harness.pty
  (:require [jolt.pty :as pty]
            [faraday.harness.ansi :as ansi]))

;; strip-ansi lives in the pure faraday.harness.ansi (writ-checked); re-export
;; it here so this namespace is the one seam for the PTY harness.
(def strip-ansi ansi/strip-ansi)

(defn spawn!
  "Spawn cmd-args (a seq of strings) with the PTY secondary as the child's
  stdio. Returns {:primary-fd :proc :secondary-name}. Read/write the primary
  fd to talk to the child; close! tears it down."
  [cmd-args]
  (let [{:keys [primary-fd secondary-fd secondary-name]} (pty/open-pty!)]
    (try
      (let [pb (ProcessBuilder. (into-array String cmd-args))]
        (.redirectInput pb (java.io.File. secondary-name))
        (.redirectOutput pb (java.io.File. secondary-name))
        (.redirectError pb (java.io.File. secondary-name))
        (let [proc (.start pb)]
          (pty/close! secondary-fd)
          {:primary-fd primary-fd :proc proc :secondary-name secondary-name}))
      (catch Throwable e
        (pty/close-pty! {:primary-fd primary-fd :secondary-fd secondary-fd})
        (throw e)))))

(defn read-bytes
  "Read up to n bytes from the primary fd (blocking). Returns a byte-array."
  [h n]
  (pty/read-fd (:primary-fd h) n))

(defn read-str
  "Read up to n bytes from the primary and decode as UTF-8."
  [h n]
  (String. (pty/read-fd (:primary-fd h) n) "UTF-8"))

(defn write-str
  "Write a UTF-8 string to the primary fd (keystrokes to the child)."
  [h s]
  (pty/write-fd (:primary-fd h) (.getBytes ^String s "UTF-8")))

(defn close!
  "Destroy the child and close the primary fd. Idempotent."
  [h]
  (when h
    (try (.destroy (:proc h)) (catch Throwable _))
    (pty/close! (:primary-fd h)))
  nil)
