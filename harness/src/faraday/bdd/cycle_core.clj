;; faraday.bdd.cycle-core — the M0 (nc-24FF) pure core: the boundary edge
;; scanner. No I/O, no effect: {path content} pairs in, {[prefix ns] [paths]}
;; out. The step defs (faraday.bdd.cycle-steps) do the tree walking; this is
;; the part writ can prove.
(ns faraday.bdd.cycle-core
  (:require [clojure.string :as str]))

(def boundary-pairs
  "The forbidden edges: [owner path prefix, forbidden ns]. The board leaf
  requires neither console nor harness either — it is the leaf both sit on."
  [["harness/" "console"]
   ["console/" "harness"]
   ["board/"   "console"]
   ["board/"   "harness"]])

(defn strip-comments
  "Drop ;; line comments (to end of line), so a mention in a comment is not
  an edge. Strings are left alone — the require-vector regex never matches
  their bodies."
  [src]
  (str/replace src #"(?m);;.*$" ""))

(defn forbidden-edges
  "Scan {path content} pairs for require edges across the boundary-pairs.
  Returns {[prefix ns] [paths]} — the paths whose comment-stripped source
  requires faraday.<forbidden-ns>.* (or = faraday.<forbidden-ns>) via
  require-vector syntax."
  [files]
  (into {}
    (for [[prefix forbidden] boundary-pairs]
      (let [re (re-pattern (str "\\[faraday\\." forbidden "[.\\]]"
                                "|\\(require[^)]*faraday\\." forbidden "[.\\s)]"))]
        [[prefix forbidden]
         (->> files
              (filter (fn [[p _]] (str/starts-with? p prefix)))
              (keep (fn [[p src]] (when (re-find re (strip-comments src)) p)))
              vec)]))))
