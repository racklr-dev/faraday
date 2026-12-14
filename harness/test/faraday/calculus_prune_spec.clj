;; faraday.calculus-prune-spec — the writ spec for faraday.calculus.prune.
;; States what prune-tool-output means: a short output passes through unchanged,
;; a long one collapses to a strictly shorter one-line summary.
(ns faraday.calculus-prune-spec
  (:require [faraday.calculus.prune :as p]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.calculus.prune {:require :tested})

(ann prune-tool-output [Content String -> Summary])

;; a content string of exactly n chars
(defn str-of [n] (apply str (repeat n "x")))

;; a summary is a one-line string bounded by the prune floor: an output at or
;; under the floor passes through UNCHANGED (short-output-passes-through), so a
;; 200-char cap would contradict that law -- the bound is the floor itself.
(refine Summary [s String] (<= (count s) 500))

(refine Content String)


;; an output at or under the prune floor passes through unchanged
(law short-output-passes-through
  (forall [tool String, n Nat]
    (=> (<= n 500) (= (str-of n) (prune-tool-output tool (str-of n))))))

;; an output over the floor collapses to a summary strictly shorter than it
(law long-output-is-summarized
  (forall [tool String, n Nat]
    (< (count (prune-tool-output tool (str-of (+ 501 n))))
       (+ 501 n))))
