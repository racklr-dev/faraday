;; faraday.harness.paren — the delimiter probe under writ.
(ns faraday.paren-spec
  (:require [faraday.harness.paren :as p]))

(ann clj-file? [Any -> Any])
(ann parses? [Any -> Any])

(spec faraday.harness.paren {:require :tested}

  (law clj-file-detects-extensions
    (and (p/clj-file? "a/b.clj") (p/clj-file? "x.edn") (not (p/clj-file? "a.txt"))))

  (law parses-accepts-balanced
    (true? (p/parses? "(defn f [] 1)")))

  (law parses-rejects-unbalanced
    (false? (p/parses? "(defn f [] 1"))))
