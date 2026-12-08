;; faraday.mycelium-spec — the writ spec for faraday.mycelium's dispatch
;; bridge (D4/D6/D7): `route` folds over [pred result-key] edges and returns
;; the first result-key whose predicate holds over the data; a :data predicate
;; IS a faraday.policy EDN form (check-form rejects, eval-form interprets),
;; so there is no second predicate interpreter. Pins first-match-wins, the
;; nil/no-match case, the policy-DSL dispatch, and the rejected-form no-match.
(ns faraday.mycelium-spec
  (:require [faraday.mycelium :as myc]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.mycelium {:require :tested})

(ann route [(Map Any Any) (Vec Any) -> Any])
(ann eval-predicate [Any Any -> Any])

(refine ResultKey [k Any] (or (keyword? k) (nil? k)))

;; route takes (data, edges) to a result-key (keyword or nil).
(graph route
  {:states {:data (Map Any Any), :result-key ResultKey}
   :edges  {:data {[route (Vec Any)] #{:result-key}}}})

;; first-match wins: x=3 matches BOTH number? and pos?, so a first-vs-last
;; mutation is caught (returns :first, not :second).
(law first-match-wins
  (= :first
     (myc/route {:x 3}
                [[{:mime :data :form [:number? [:get :x]] :hash "h1"} :first]
                 [{:mime :data :form [:pos?    [:get :x]] :hash "h2"} :second]])))

;; a non-matching predicate set routes to nil (no edge fires)
(law no-match-is-nil
  (nil? (myc/route {:x -1}
                   [[{:mime :data :form [:pos? [:get :x]] :hash "h1"} :pos]])))

;; no edges -> nil
(law empty-edges-is-nil
  (nil? (myc/route {:x 1} [])))

;; a :data predicate is interpreted by faraday.policy's eval-form (D7):
;; [:> [:get :x] 10] reads the :x key and compares
(law data-predicate-uses-policy-dsl
  (and (= :big
          (myc/route {:x 20}
                     [[{:mime :data :form [:> [:get :x] 10] :hash "h"} :big]]))
       (nil? (myc/route {:x 5}
                        [[{:mime :data :form [:> [:get :x] 10] :hash "h"} :big]]))))

;; a :fasl predicate calls its :f fn over the data
(law fasl-predicate-dispatches
  (= :even
     (myc/route {:x 4}
                [[{:mime :fasl :f (fn [d] (even? (:x d))) :hash "h"} :even]
                 [{:mime :data :form [:pos? [:get :x]] :hash "h2"} :pos]])))

;; a :data form reading a key the data lacks is rejected by check-form -> no-match
(law rejected-data-form-is-no-match
  (nil? (myc/route {:x 1}
                   [[{:mime :data :form [:get :missing-key] :hash "h"} :k]])))
