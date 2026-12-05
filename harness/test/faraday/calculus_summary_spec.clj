;; faraday.calculus-summary-spec — the writ spec for faraday.calculus.summary.
;; States what the pure functions mean, so writ can test the laws over
;; generated inputs (the behavior half lives in spec/calculus.feature, which
;; tags these laws with @covered-by-writ).
(ns faraday.calculus-summary-spec
  (:require [clojure.string :as str]
            [faraday.calculus.summary :as s]
            [faraday.calculus.delimiter :as delimiter]
            [writ.spec :refer [spec ann refine law graph]]))

(spec faraday.calculus.summary {:require :tested})

(ann summary-budget [Nat -> Nat])
(ann build-summary-prompt [String Nat String -> String])

(refine Budget [n Nat] (<= 200 n 2000))

(graph summary
  {:states {:tokens Nat, :budget Budget}
   :edges  {:tokens {[summary-budget] #{:budget}}}})

;; the summary budget is always inside the sane band [200, 2000]
(law budget-stays-in-band
  (forall [t Nat] (<= 200 (summary-budget t) 2000)))

;; and it hits the floor and ceiling exactly
(law budget-hits-the-floor-and-ceiling
  (and (= 200 (summary-budget 0))
       (= 2000 (summary-budget 100000))))

;; the summary prompt always names the compression sections it asks for
(law prompt-names-the-sections
  (forall [turns String, budget Nat, focus String]
    (and (str/includes? (s/build-summary-prompt turns budget focus) "Active Task")
         (str/includes? (s/build-summary-prompt turns budget focus) "Blocked"))))

;; the prompt wraps the turns in the reference-material fence
(law prompt-wraps-the-turns
  (forall [turns String]
    (and (str/starts-with? (s/build-summary-prompt turns 200 "") "Compress the session transcript")
         (str/includes? (s/build-summary-prompt turns 200 "") delimiter/open-delimiter)
         (str/ends-with? (s/build-summary-prompt turns 200 "") delimiter/close-delimiter))))
