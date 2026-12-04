;; faraday.calculus-prune-spec — the writ spec for faraday.calculus.prune.
;; States what prune-tool-output means: a short output passes through unchanged,
;; a long one collapses to a strictly shorter one-line summary.
(ns faraday.calculus-prune-spec
  (:require [faraday.calculus.prune :as p]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.calculus.prune {:require :tested})

(ann prune-tool-output [String String -> String])

;; a content string of exactly n chars
(defn str-of [n] (apply str (repeat n "x")))

;; a summary is a one-line, bounded string (<= 200 chars)
(refine Summary [s String] (<= (count s) 200))

(graph prune
  {:states {:content String, :summary Summary}
   :edges  {:content {[prune-tool-output String] #{:summary}}}})

;; an output at or under the prune floor passes through unchanged
(law short-output-passes-through
  (forall [tool String, n Nat]
    (=> (<= n 500) (= (str-of n) (prune-tool-output tool (str-of n))))))

;; an output over the floor collapses to a summary strictly shorter than it
(law long-output-is-summarized
  (forall [tool String, n Nat]
    (< (count (prune-tool-output tool (str-of (+ 501 n))))
       (+ 501 n))))
