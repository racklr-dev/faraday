;; faraday.bdd.cycle-steps — Gherkin step defs for spec/console_m0_board_leaf.feature.
;;
;; M0 (nc-24FF) broke the harness<->console dependency cycle: the board domain
;; (model + sampler, plane runtime stack, view projections) lives in the
;; faraday.board leaf, and both harness and console depend on the leaf instead
;; of each other. The pure edge scanner is faraday.bdd.cycle-core (writ-proven);
;; these steps do the tree walking and the classpath surface checks.
;;   Run: make spec
(ns faraday.bdd.cycle-steps
  (:require [clojure.string :as str]
            [faraday.bdd.cycle-core :as core]))

(defn scan-tree
  "Walk `dir` (relative to cwd) and return [[label+subpath content] ...] for
  every .clj file, so forbidden-edges can match paths against the prefixes.
  The runner's cwd is harness/ (make spec), so the sibling modules are
  reached as ../console and ../board."
  [dir label]
  (let [d (java.io.File. dir)]
    (when (.isDirectory d)
      (->> (file-seq d)
           (filter #(.isFile %))
           (filter #(str/ends-with? (.getName %) ".clj"))
           (map (fn [f]
                  [(str label (.substring (.getPath f) (inc (count dir))))
                   (slurp f)]))
           vec))))

(defn real-tree-violations
  "Scan the real trees (cwd = harness/, the make-spec convention) and return
  the non-empty forbidden edges."
  []
  (let [files (into [] cat [(scan-tree "src" "harness/")
                            (scan-tree "../console/src" "console/")
                            (scan-tree "../board/src" "board/")])
        v (core/forbidden-edges files)]
    (remove (fn [[_ paths]] (empty? paths)) v)))

(def raw-defs
  [[#"^Given the console and harness modules on the classpath$"
    (fn []
      ;; M0's guarantee: the board leaf resolves on this classpath, and the
      ;; harness console client is the leaf's terminal client.
      (doseq [s '[faraday.board faraday.board.runtime faraday.board.views.glimmer
                  faraday.harness.console]]
        (require s))
      (let [missing (remove (fn [v] (resolve v))
                            '[faraday.board/board
                              faraday.board.runtime/open-runtime!
                              faraday.harness.console/run!])]
        (when (seq missing)
          (throw (ex-info "leaf surface incomplete" {:missing missing})))
        true))]

   [#"^When the board runtime is required from the new leaf module$"
    (fn []
      ;; the leaf carries the full runtime surface the console client used to
      ;; reach through faraday.console: open the stack, seed/sample the board,
      ;; record runs, drive the sampler, render the dashboard.
      (boolean (every? (fn [v] (resolve v))
                       '[faraday.board.runtime/open-runtime!
                         faraday.board/sample!
                         faraday.board/seed-config!
                         faraday.board/start-sampler!
                         faraday.board/record-run!
                         faraday.board.views.glimmer/app])))]

   [#"^Then no harness ns requires a console ns and no console ns requires a harness ns$"
    (fn []
      (let [bad (real-tree-violations)]
        (when (seq bad)
          (throw (ex-info "forbidden dependency edges remain" {:edges bad})))
        true))]])

(def defs raw-defs)
