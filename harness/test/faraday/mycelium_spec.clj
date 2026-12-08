;; faraday.mycelium-spec — the writ spec for faraday.mycelium's dispatch
;; bridge (D4/D6/D7): `route` folds over [pred result-key] edges and returns
;; the first result-key whose predicate holds over the data; a :data predicate
;; IS a faraday.policy EDN form (check-form rejects, eval-form interprets),
;; so there is no second predicate interpreter. Pins first-match-wins, the
;; nil/no-match case, the policy-DSL dispatch, and the rejected-form no-match.
;;
;; UC6 adds the guardrail VERDICT lattice: coerce-verdict/verdict-holds?/
;; verdict-not/combine-verdicts compose pass/nudge/fail/block, eval-verdict/
;; route-verdict make the dispatch decision a verdict (block = hard deny,
;; distinct from fail = silent no-match).
(ns faraday.mycelium-spec
  (:require [faraday.mycelium :as myc]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.mycelium {:require :tested})

(ann route [(Map Any Any) (Vec Any) -> Any])
(ann eval-predicate [Any Any -> Any])
(ann eval-verdict [Any Any -> Any])
(ann coerce-verdict [Any -> Any])
(ann verdict-holds? [Any -> Any])
(ann verdict-not [Any -> Any])
(ann combine-verdicts [Any Any -> Any])
(ann route-verdict [Any Any -> Any])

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

;; -- UC6: the guardrail verdict lattice --------------------------------------

;; coerce-verdict maps the guardrail return shapes to the lattice
(law coerce-maps-truthiness
  (and (= :pass (:verdict (myc/coerce-verdict true)))
       (= :pass (:verdict (myc/coerce-verdict 42)))
       (= :fail (:verdict (myc/coerce-verdict nil)))
       (= :fail (:verdict (myc/coerce-verdict false)))))

;; a verdict map passes through with its verdict + reason
(law coerce-passes-verdict-map
  (= {:verdict :block :reason "no"}
     (myc/coerce-verdict {:verdict :block :reason "no"})))

;; an unknown verdict is a fail (dispatch no-match), never a block
(law coerce-unknown-verdict-is-fail
  (= :fail (:verdict (myc/coerce-verdict {:verdict :huh :reason "?"}))))

;; verdict-holds?: pass/nudge hold, fail/block do not
(law holds-is-the-hold-axis
  (and (myc/verdict-holds? :pass)
       (myc/verdict-holds? :nudge)
       (not (myc/verdict-holds? :fail))
       (not (myc/verdict-holds? :block))))

;; verdict-not is an involution: pass<->fail, nudge<->block
(law not-is-an-involution
  (and (= :fail (myc/verdict-not :pass))
       (= :pass (myc/verdict-not :fail))
       (= :block (myc/verdict-not :nudge))
       (= :nudge (myc/verdict-not :block))
       (= :pass (myc/verdict-not (myc/verdict-not :pass)))
       (= :nudge (myc/verdict-not (myc/verdict-not :nudge)))))

;; :and takes the most severe verdict (block sticky, fail over nudge over pass)
(law and-is-most-severe
  (and (= :block (:verdict (myc/combine-verdicts :and [:pass :block])))
       (= :fail  (:verdict (myc/combine-verdicts :and [:pass :fail])))
       (= :nudge (:verdict (myc/combine-verdicts :and [:pass :nudge])))
       (= :pass  (:verdict (myc/combine-verdicts :and [:pass :pass])))))

;; :or holds on any pass, and a hard deny sticks over a soft one (no fail-open)
(law or-holds-and-block-sticks
  (and (= :pass  (:verdict (myc/combine-verdicts :or [:pass :fail])))
       (= :nudge (:verdict (myc/combine-verdicts :or [:nudge :fail])))
       (= :block (:verdict (myc/combine-verdicts :or [:block :fail])))
       (= :fail  (:verdict (myc/combine-verdicts :or [:fail :fail])))))

;; empty composition: vacuous truth for :and, vacuous false for :or
(law empty-composition-is-vacuous
  (and (= :pass (:verdict (myc/combine-verdicts :and [])))
       (= :fail (:verdict (myc/combine-verdicts :or [])))))

;; combine-verdicts :not negates the single verdict (the :not path)
(law combine-not-negates
  (and (= :fail  (:verdict (myc/combine-verdicts :not [:pass])))
       (= :block (:verdict (myc/combine-verdicts :not [:nudge])))))

;; a :fasl predicate returning a :block verdict does NOT fire route (the UC6 fix)
(law fasl-block-does-not-route
  (nil? (myc/route {:x 1}
                   [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h"} :k]])))

;; route-verdict distinguishes a hard deny from a silent no-match
(law route-verdict-reports-block
  (and (= {:result-key nil :verdict :block :reason "no"}
          (myc/route-verdict {:x 1}
                             [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h"} :k]]))
       (= :fail (:verdict (myc/route-verdict {:x -1}
                                             [[{:mime :data :form [:pos? [:get :x]] :hash "h"} :pos]])))))

;; route-verdict returns the held result-key + verdict for a pass
(law route-verdict-returns-held-key
  (= {:result-key :big :verdict :pass :reason nil}
     (myc/route-verdict {:x 20}
                        [[{:mime :data :form [:> [:get :x] 10] :hash "h"} :big]])))
