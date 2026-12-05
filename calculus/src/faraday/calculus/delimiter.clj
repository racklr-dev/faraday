;; faraday.calculus.delimiter — march delimiter_safety: fence untrusted
;; reference material (a tool result / transcript) inside OPEN/CLOSE markers so
;; a model can't smuggle the markers and 'escape' the fence, and strip any
;; markers the untrusted input already carried. Pure, so writ can check it.
(ns faraday.calculus.delimiter
  (:require [clojure.string :as str]))

(def open-delimiter
  "march OPEN — the fence's opening marker."
  "<<<UNTRUSTED-REFERENCE-MATERIAL>>>")

(def close-delimiter
  "march CLOSE — the fence's closing marker."
  "<<<END-UNTRUSTED-REFERENCE-MATERIAL>>>")

(defn injection-free?
  "march prompt_injection_check: true when the input carries neither marker.
  An untrusted input that already contains OPEN/CLOSE could close the fence
  early and inject instructions, so it must be stripped before wrapping."
  [input]
  (let [s (str input)]
    (not (or (str/includes? s open-delimiter)
             (str/includes? s close-delimiter)))))

(defn strip-delimiters
  "march strip_output: remove every occurrence of either marker from the text."
  [text]
  (-> text str (str/replace open-delimiter "") (str/replace close-delimiter "")))

(defn wrap-reference
  "Wrap reference material in a fresh fence, first stripping any smuggled
  markers so the result can never contain an inner OPEN/CLOSE."
  [material]
  (str open-delimiter "\n" (strip-delimiters material) "\n" close-delimiter))
