;; faraday.cycle-spec — writ laws over the M0 pure core: forbidden-edges
;; reports exactly the require edges that cross a boundary (harness->console,
;; console->harness, board leaf isolation), and never a comment mention or a
;; stub string.
(ns faraday.cycle-spec
  (:require [faraday.bdd.cycle-core :as core]
            [writ.spec :refer [spec ann law graph refine]]))

(spec faraday.bdd.cycle-core {:require :tested})

(ann forbidden-edges [Files -> Edges])
(ann strip-comments [String -> String])

;; The scan maps {path content} file pairs to {[prefix ns] [violating paths]}:
;; the same transition the step makes over the real trees, over generated sets.
(refine Files (Map String String))
(refine Edges (Map Any Any))

(graph {:start Files :final [Edges]})

(law clean-tree-has-no-edges
  (let [v (core/forbidden-edges {"harness/src/a.clj" "(ns a) (:require [faraday.board :as b])"
                                 "console/src/c.clj" "(ns c) (:require [faraday.board :as b])"})]
    (every? empty? (vals v))))

(law harness-require-of-console-is-an-edge
  (= ["harness/src/a.clj"]
     (get (core/forbidden-edges {"harness/src/a.clj" "(ns a) (:require [faraday.console.board :as b])"})
          ["harness/" "console"])))

(law console-require-of-harness-is-an-edge
  (= ["console/src/c.clj"]
     (get (core/forbidden-edges {"console/src/c.clj" "(ns c) (:require [faraday.harness.x :as h])"})
          ["console/" "harness"])))

(law board-leaf-requires-nothing-across-the-boundary
  (let [v (core/forbidden-edges {"board/src/b.clj" "(ns b) (:require [faraday.console.x :as c] [faraday.harness.y :as h])"})]
    (= ["board/src/b.clj"] (get v ["board/" "console"]))
    (= ["board/src/b.clj"] (get v ["board/" "harness"]))))

(law comment-mentions-and-stub-strings-are-not-edges
  (let [v (core/forbidden-edges {"harness/src/a.clj" ";; `faraday serve` is (faraday.console.main)\n(ns a)"
                                 "harness/src/b.clj" "(ns b) (def s \"faraday.console.marketplace\")"})]
    (empty? (get v ["harness/" "console"]))))
