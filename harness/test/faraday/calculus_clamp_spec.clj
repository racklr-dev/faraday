;; faraday.calculus-clamp-spec — the writ spec for the hard block on large
;; reads. clamp-text truncates an oversized tool-result text to the ceiling and
;; appends a pagination / line-numbered-read hint; clamp-result does that to a
;; run_shell-shaped result's text fields while preserving :status/:exit. These
;; are the laws that make the block trustworthy: small results pass through
;; verbatim, oversized ones are cut and pointed at a paginated read, clamping is
;; idempotent, and the tool's status/exit survive. Pure — the limit is explicit.
(ns faraday.calculus-clamp-spec
  (:require [faraday.calculus.clamp :as c]
            [writ.spec :refer [spec ann refine law]]))

(spec faraday.calculus.clamp {:require :tested})

;; The two result shapes: clamp-text's {:text :truncated? :shown :total} and
;; the run_shell-shaped result clamp-result returns. refine declares them.
(refine ClampTextResult (Map Keyword Any))
(refine ClampResult (Map Keyword Any))

(ann clamp-text [String Nat -> ClampTextResult])
(ann clamp-result [ClampResult Nat -> ClampResult])

;; small text passes through verbatim — the identity under the limit
(law clamp-text-small-is-identity
  (= "abc" (:text (c/clamp-text "abc" 10))))

;; empty text is empty
(law clamp-text-empty-is-empty
  (= "" (:text (c/clamp-text "" 10))))

;; :shown never exceeds the limit or the text length, whichever is larger
(law clamp-text-shown-bounded
  (forall [s String] (<= (:shown (c/clamp-text s 100)) (max 100 (count s)))))

;; a result under the limit is never marked truncated
(law clamp-result-small-not-truncated
  (= nil (:truncated? (c/clamp-result {:status :ok :exit 0 :stdout "hi" :stderr ""} 100))))

;; status and exit survive clamping — the tool loop still reads it as :ok
(law clamp-result-preserves-status
  (= :ok (:status (c/clamp-result {:status :ok :exit 0
                                   :stdout (apply str (repeat 70000 "x"))
                                   :stderr ""} 100))))

;; clamping is idempotent — a second pass leaves an already-cut result untouched
(law clamp-result-idempotent
  (= (c/clamp-result (c/clamp-result {:status :ok :exit 0
                                      :stdout (apply str (repeat 70000 "x"))
                                      :stderr ""} 100) 100)
     (c/clamp-result {:status :ok :exit 0
                      :stdout (apply str (repeat 70000 "x"))
                      :stderr ""} 100)))

;; stdout is cut under the limit
(law clamp-result-clamps-stdout
  (< (count (:stdout (c/clamp-result {:status :ok :exit 0 :stdout (apply str (repeat 70000 "x")) :stderr ""} 100))) 70000))

;; stderr is cut under the limit
(law clamp-result-clamps-stderr
  (< (count (:stderr (c/clamp-result {:status :ok :exit 0 :stdout "" :stderr (apply str (repeat 70000 "y"))} 100))) 70000))
