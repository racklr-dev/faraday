;; faraday.harness.cycle-test — pin M0 (nc-24FF): the pure edge scan catches
;; real require violations over generated file sets and ignores comments and
;; stub strings; and the actual harness/console/board source trees carry no
;; cross-boundary require edges.
(ns faraday.harness.cycle-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.bdd.cycle-core :as core]
            [faraday.bdd.cycle-steps :as steps]))

(deftest no-forbidden-edges
  (let [bad (steps/real-tree-violations)]
    (is (seq (steps/scan-tree "src" "harness/"))
        "the scan found no harness sources - cwd is not harness/")
    (is (empty? bad) (str "forbidden edges: " bad))))

(deftest pure-scan-catches-generated-violations
  (is (= ["harness/src/a.clj"]
         (get (core/forbidden-edges {"harness/src/a.clj" "(ns a) (:require [faraday.console.board :as b])"})
              ["harness/" "console"])))
  (is (empty? (get (core/forbidden-edges {"harness/src/a.clj" ";; faraday.console.main\n(ns a)"
                                          "harness/src/b.clj" "(ns b) (def s \"faraday.console.routes\")"})
                   ["harness/" "console"])))
  (is (= ["board/src/b.clj"]
         (get (core/forbidden-edges {"board/src/b.clj" "(:require [faraday.harness.x :as h])"})
              ["board/" "harness"]))))

(let [s (clojure.test/run-tests 'faraday.harness.cycle-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
