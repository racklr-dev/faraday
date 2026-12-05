;; faraday.calculus-delimiter-spec — the writ spec for march delimiter_safety:
;; the OPEN/CLOSE fence around untrusted reference material, the injection
;; check, and the marker strip.
(ns faraday.calculus-delimiter-spec
  (:require [clojure.string :as str]
            [faraday.calculus.delimiter :as d]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.calculus.delimiter {:require :tested})

(ann injection-free? [String -> Any])
(ann strip-delimiters [String -> String])
(ann wrap-reference [String -> String])

;; a stripped string carries neither marker
(refine Fenced [s String]
  (not (or (str/includes? s d/open-delimiter) (str/includes? s d/close-delimiter))))

(graph strip-delimiters
  {:states {:text String :stripped Fenced}
   :edges  {:text {[strip-delimiters] #{:stripped}}}})

;; a plain input is injection-free
(law plain-input-is-injection-free
  (d/injection-free? "hello world"))

;; an input smuggling the open marker is an injection
(law open-marker-is-an-injection
  (not (d/injection-free? (str "x" d/open-delimiter "y"))))

;; an input smuggling the close marker is an injection too
(law close-marker-is-an-injection
  (not (d/injection-free? (str "x" d/close-delimiter "y"))))

;; strip removes both markers
(law strip-removes-the-markers
  (= "abc" (d/strip-delimiters (str d/open-delimiter "abc" d/close-delimiter))))

;; wrap fences the material in a fresh OPEN/CLOSE pair
(law wrap-fences-the-material
  (forall [m String]
    (let [w (d/wrap-reference m)]
      (and (str/starts-with? w d/open-delimiter)
           (str/ends-with? w d/close-delimiter)))))

;; the fenced body itself is marker-free (a smuggled marker is stripped)
(law wrap-strips-smuggled-markers
  (forall [m String]
    (d/injection-free? (d/strip-delimiters
                        (d/wrap-reference (str d/open-delimiter m d/close-delimiter))))))
