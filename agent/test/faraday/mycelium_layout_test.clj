;; faraday.mycelium-layout-test — hermetic tests for faraday.mycelium.layout: the
;; graph placed as coordinates a view can draw. Ranks come from the entry
;; mycelium roots reachability at, so a branching workflow puts its branches in
;; the column after the branch point and the layout is deterministic — the same
;; workflow always draws the same way, which is what makes a graph readable.
;;   Run: cd agent && jolt run test/faraday/mycelium_layout_test.clj
(ns faraday.mycelium-layout-test
  (:require [faraday.mycelium.graph :as mg]
            [faraday.mycelium.layout :as lay]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def approval
  {:cells {:start :a :categorize :b :auto :c :request :d :notify :e}
   :edges {:start {:valid :categorize :default :end}
           :categorize {:small :auto :default :request}
           :auto :notify :request :notify}})

;; -- ranks follow the entry ----------------------------------------------------
(let [l (lay/layout (mg/graph approval))
      rank (into {} (map (fn [n] [(:name n) (:rank n)]) (:nodes l)))]
  (check "the entry is rank 0" 0 (rank :start))
  (check "a cell one step away is rank 1" 1 (rank :categorize))
  (check "both branches sit in the column after the branch point"
         [2 2] [(rank :auto) (rank :request)])
  (check "the merge point is past both branches" 3 (rank :notify)))

;; -- placement -----------------------------------------------------------------
(let [l (lay/layout (mg/graph approval))]
  (check "every cell is placed" 5 (count (:nodes l)))
  (check "the start is marked" :start (:name (first (filter :start? (:nodes l)))))
  (check "an edge to :end — a terminal that is not a cell — is not drawn"
         false (boolean (some #{:end} (map :to (:edges l)))))
  (check "an edge carries its endpoints' coordinates"
         true (every? (fn [e] (and (number? (:x1 e)) (number? (:y2 e)))) (:edges l)))
  (check "the canvas is sized from where the cells landed"
         true (and (> (:width l) 0) (> (:height l) 200))))

;; -- determinism and emptiness -------------------------------------------------
(check "the same graph lays out the same way"
       (lay/layout (mg/graph approval)) (lay/layout (mg/graph approval)))
(check "an empty graph is a zero-cell drawing, not a crash"
       [] (:nodes (lay/layout (mg/graph nil))))
(check "a cyclic manifest does not hang: ranks stop"
       true (some? (:width (lay/layout {:nodes [{:name :a} {:name :b}]
                                        :edges [{:from :a :to :b} {:from :b :to :a}]}))))

(println "ALL MYCELIUM LAYOUT TESTS PASSED")
