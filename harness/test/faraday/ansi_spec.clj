;; faraday.harness.ansi-spec — the writ spec for the pure PTY half: strip-ansi.
;; States what stripping ANSI CSI sequences means, so writ can test it over
;; generated strings (the behavior half lives in spec/pty.feature).
(ns faraday.ansi-spec
  (:require [clojure.string :as str]
            [faraday.harness.ansi :as ansi]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.harness.ansi {:require :tested})

(ann strip-ansi [String -> String])
(ann style [String Any -> String])

;; a "clean" string has no escape character left to strip
(refine Clean [s String] (not (str/includes? s (str (char 27)))))

(graph strip-ansi
  {:states {:raw String, :clean Clean}
   :edges  {:raw {[strip-ansi] #{:clean}}}})

;; a plain string has no escapes to strip
(law plain-text-passes-through
  (= "hello" (ansi/strip-ansi "hello")))

;; a CSI color code is removed, the text around it kept
(law color-code-is-stripped
  (= "hire" (ansi/strip-ansi (str "hi" (char 27) "[31m" "re"))))

;; the alternate-screen escape is stripped too
(law alternate-screen-is-stripped
  (= "" (ansi/strip-ansi (str (char 27) "[?1049h"))))

;; stripping is idempotent: a second pass changes nothing
(law stripping-is-idempotent
  (forall [s String]
    (= (ansi/strip-ansi s) (ansi/strip-ansi (ansi/strip-ansi s)))))

;; style then strip is the identity (emit is the symmetric inverse of strip)
(law style-then-strip-round-trips
  (forall [s String]
    (= s (ansi/strip-ansi (ansi/style s :red)))))

;; no styles leaves the text unstyled (plain passthrough)
(law style-without-styles-is-passthrough
  (= "hi" (ansi/style "hi")))

;; a styled string actually starts with an escape (not a plain passthrough)
(law style-emits-ansi
  (str/starts-with? (ansi/style "hi" :red) (str (char 27) "[")))
