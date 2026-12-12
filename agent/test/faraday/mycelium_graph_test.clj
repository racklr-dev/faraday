;; faraday.mycelium-graph-test — hermetic tests for faraday.mycelium.graph: the
;; manifest read as a graph, in both forms mycelium accepts. The pipeline cases
;; assert mycelium's OWN expansion (a chain of consecutive pairs plus a final
;; edge to :end), because the graph a view draws has to be the graph mycelium
;; runs. No mycelium on the classpath here and none needed: this namespace reads
;; manifests, it does not validate them.
;;   Run: cd agent && jolt run test/faraday/mycelium_graph_test.clj
(ns faraday.mycelium-graph-test
  (:require [faraday.mycelium.graph :as mg]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def pipeline {:cells {:start :math/double :add :math/add-ten}
               :pipeline [:start :add]})

(def approval
  "The general form, in mycelium's own examples' shape."
  {:cells {:start :expense/validate :categorize :expense/categorize
           :auto :expense/auto-approve :notify :expense/notify}
   :edges {:start {:valid :categorize :default :end}
           :categorize {:small :auto :default :notify}
           :auto :notify :notify :end}
   :dispatches {:start [[:valid (fn [_] true)]]}})

;; -- the pipeline shorthand expands the way mycelium expands it ----------------
(check "a pipeline declares its form" :pipeline (mg/form pipeline))
(check "a pipeline expands to a chain plus :end"
       [{:from :start :label nil :to :add}
        {:from :add :label nil :to :end}]
       (:edges (mg/graph pipeline)))

;; -- the general form keeps its dispatch labels --------------------------------
(check "edges+dispatches declares its form" :edges (mg/form approval))
(check "every label is an edge, :default among them"
       [{:from :start :label :valid :to :categorize}
        {:from :start :label :default :to :end}
        {:from :categorize :label :small :to :auto}
        {:from :categorize :label :default :to :notify}
        {:from :auto :label nil :to :notify}
        {:from :notify :label nil :to :end}]
       (:edges (mg/graph approval)))
(check "the entry mycelium roots reachability at is marked"
       :start (:name (first (filter :start? (:nodes (mg/graph approval))))))

;; -- a cell-def reads as easily as a cell id -----------------------------------
(check "a cell-def yields the cell id it names"
       [{:name :start :cell :math/double :start? true}]
       (:nodes (mg/graph {:cells {:start {:id :math/double :schema {}}}
                          :pipeline [:start]})))

;; -- nothing is an empty graph, not a crash ------------------------------------
(check "nil draws nothing" {:nodes [] :edges []} (mg/graph nil))
(check "a non-map draws nothing" {:nodes [] :edges []} (mg/graph "nope"))
(check "a manifest with no graph declares none" :none (mg/form {:cells {:a :x}}))
(check "and draws no edges" [] (:edges (mg/graph {:cells {:a :x}})))

;; -- the graph reads as lines --------------------------------------------------
(check "a pipeline reads as lines" ["start --> add" "add --> end"] (mg/line pipeline))
(check "labels appear on the edge that has them"
       ["start --valid--> categorize" "categorize --> end"]
       (mg/line {:cells {:start :a :categorize :b :end :c}
                 :edges {:start {:valid :categorize} :categorize :end}}))
(check "an empty manifest draws no lines" [] (mg/line nil))

(println "ALL MYCELIUM GRAPH TESTS PASSED")
