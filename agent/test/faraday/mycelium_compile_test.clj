;; faraday.mycelium-compile-test — UC7: cross-workflow compile.
;; Proves schema-conflicts + compile-system (writ-checked in mycelium_spec.clj)
;; detect the compile-time honesty invariant on a real multi-route manifest:
;; a cell shared across workflows with different schemas is flagged, shared
;; cells and the resource union are aggregated, and system->dot emits the graph.
;; Run: cd agent && jolt run test/faraday/mycelium_compile_test.clj
(ns faraday.mycelium-compile-test
  (:require [clojure.string :as str]
            [faraday.mycelium :as myc]))

(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; a realistic three-route system: a shared grep cell typed :str in :search but
;; :int in :index (the conflict); a shared read cell with one schema (no
;; conflict); per-route resources.
(let [system
      {:search {:cells {:grep {:id :grep :schema {:in :str} :requires [:sandbox]}
                       :outline {:id :outline :schema {:in :doc}}}}
       :index  {:cells {:grep {:id :grep :schema {:in :int} :requires [:fs]}
                        :read {:id :read :schema {:in :path} :requires [:fs]}}}
       :refine {:cells {:read {:id :read :schema {:in :path}}}}}
      compiled (myc/compile-system system)]

  ;; the one conflict: :grep is typed :str in :search but :int in :index
  (check "compile: flags the shared grep cell's schema conflict"
         [{:cell-id :grep :routes [:index :search]
           :schemas [{:in :int} {:in :str}]}]
         (:schema-conflicts compiled))

  ;; :read shares ONE schema across :index and :refine -> no conflict
  (check "compile: a shared cell with one schema is not a conflict"
         true
         (not-any? #(= :read (:cell-id %)) (:schema-conflicts compiled)))

  ;; shared cells are those used by 2+ routes (grep, read), not outline
  (check "compile: shared-cells are grep + read"
         #{:grep :read}
         (:shared-cells compiled))

  ;; resources-needed is the union of every route's :requires
  (check "compile: resources-needed is the union"
         #{:sandbox :fs}
         (:resources-needed compiled))

  ;; the DOT graph names the shared cell + a cluster
  (let [dot (myc/system->dot compiled)]
    (check "dot: is a digraph naming the shared cell + a cluster"
           true
           (and (str/starts-with? dot "digraph system")
                (str/includes? dot "fillcolor=lightyellow")
                (str/includes? dot "cluster_search")))))

(println "ALL MYCELIUM COMPILE TESTS PASSED")
