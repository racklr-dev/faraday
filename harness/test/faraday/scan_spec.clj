;; faraday.harness.scan — the pure source-scanner seam (outline/grep).
(ns faraday.scan-spec
  (:require [faraday.harness.scan :as s]))

(ann outline-ranges [Any -> Any])
(ann outline-forms [Any -> Any])
(ann grep-lines [Any Any -> Any])

(spec faraday.harness.scan {:require :tested})

(law outline-ranges-finds-top-level-forms
     (= [{:start 1 :end 1 :open 0}] (s/outline-ranges "(defn f [] 1)")))

(law outline-ranges-ignores-parens-in-strings
     (= 1 (count (s/outline-ranges "(f \")\" )"))))

(law outline-ranges-ignores-line-comments
     (= 1 (count (s/outline-ranges "(f) ; ) not a form"))))

(law outline-forms-names-defns
     (= "f" (:name (first (s/outline-forms "(defn f [] 1)")))))

(law outline-forms-non-defining-name-nil
     (nil? (:name (first (s/outline-forms "(f 1)")))))

(law grep-lines-reports-matching-lines
     (= [2] (mapv :line (s/grep-lines "a\nbb\ncc" "bb"))))

(law grep-lines-empty-when-no-match
     (empty? (s/grep-lines "abc" "zzz")))
