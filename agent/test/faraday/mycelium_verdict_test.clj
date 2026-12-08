;; faraday.mycelium-verdict-test — UC6: the dispatch predicate speaks faraday's
;; guardrail verdict lattice (faraday.agent.mw's pass/nudge/fail/block), not a
;; raw boolean. Proves coerce-verdict AGREES with mw/predicate-verdict on the
;; lattice (the reuse, not a second lattice — differing only at the un-evaluable
;; case, where a dispatch no-match is :fail and a guardrail skip is :skip), and
;; that a :fasl predicate returning {:verdict :block} no longer fires route
;; (a hard deny is not a match).
(ns faraday.mycelium-verdict-test
  (:require [faraday.mycelium :as myc]
            [faraday.agent.mw :as mw]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- coerce-verdict agrees with mw/predicate-verdict (the reuse proof) --------
(check "coerce agrees with mw on true"
       (:verdict (mw/predicate-verdict true))
       (:verdict (myc/coerce-verdict true)))
(check "coerce agrees with mw on false"
       (:verdict (mw/predicate-verdict false))
       (:verdict (myc/coerce-verdict false)))
(check "coerce agrees with mw on nil"
       (:verdict (mw/predicate-verdict nil))
       (:verdict (myc/coerce-verdict nil)))
(check "coerce agrees with mw on a block map"
       (:verdict (mw/predicate-verdict {:verdict :block :reason "no"}))
       (:verdict (myc/coerce-verdict {:verdict :block :reason "no"})))
(check "coerce agrees with mw on a nudge map"
       (:verdict (mw/predicate-verdict {:verdict :nudge :reason "warn"}))
       (:verdict (myc/coerce-verdict {:verdict :nudge :reason "warn"})))
;; the ONE deliberate divergence: an unknown verdict is a guardrail :skip but a
;; dispatch :fail (a dispatch predicate that cannot be evaluated cannot fire).
(check "unknown verdict: mw skips, mycelium fails"
       [:skip :fail]
       [(:verdict (mw/predicate-verdict {:verdict :huh}))
        (:verdict (myc/coerce-verdict {:verdict :huh}))])

;; -- the :fasl block fix (UC6) -------------------------------------------------
(check "a :fasl predicate returning :block does not route"
       nil
       (myc/route {:x 1}
                  [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h"} :k]]))

(check "a :fasl predicate returning :nudge holds"
       :k
       (myc/route {:x 1}
                  [[{:mime :fasl :f (fn [_] {:verdict :nudge :reason "warn"}) :hash "h"} :k]]))

;; -- route-verdict distinguishes block from fail ------------------------------
(check "route-verdict reports a hard deny"
       {:result-key nil :verdict :block :reason "no"}
       (myc/route-verdict {:x 1}
                          [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h"} :k]]))

(check "route-verdict reports a silent no-match"
       :fail
       (:verdict (myc/route-verdict {:x -1}
                                    [[{:mime :data :form [:pos? [:get :x]] :hash "h"} :pos]])))

;; a :block on the FIRST edge stops the fold, even though a LATER edge would pass
(check "route-verdict block stops before a later pass"
       :block
       (:verdict (myc/route-verdict
                  {:x 1}
                  [[{:mime :fasl :f (fn [_] {:verdict :block :reason "no"}) :hash "h1"} :deny]
                   [{:mime :data :form [:pos? [:get :x]] :hash "h2"} :allow]])))

(println "ALL MYCELIUM VERDICT TESTS PASSED")
