;; faraday.bdd.clamp-steps — Gherkin steps for spec/clamp.feature. Drives the
;; pure large-read block: faraday.calculus.clamp clamp-text/clamp-result.
;; Hermetic: explicit limits, no stores, no network. Joins steps.clj raw-defs
;; via reduce-into before any-kw widening.
(ns faraday.bdd.clamp-steps
  (:require [faraday.calculus.clamp :as clamp]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- clamp-text -------------------------------------------------------------
   [#"^When I clamp a small text under the limit$"
    (fn [] (swap! ctx assoc :clamped (clamp/clamp-text "a short read" 100)))]
   [#"^Then the text passes through untouched$"
    (fn [] (assert! (not (:truncated? (:clamped @ctx)))
                    "a small text was truncated"))]
   [#"^When I clamp a large text over the limit$"
    (fn [] (swap! ctx assoc :clamped (clamp/clamp-text (apply str (repeat 5000 "x")) 100)))]
   [#"^Then the text is truncated to the limit$"
    (fn [] (assert! (and (:truncated? (:clamped @ctx)) (= 100 (:shown (:clamped @ctx))))
                    "a large text was not truncated to the limit"))]
   [#"^Then the truncation suggests a line-numbered read$"
    (fn [] (assert! (re-find #":start 1 :end 200" (:text (:clamped @ctx)))
                    "the hint does not suggest a line-numbered read"))]
   ;; -- clamp-result -----------------------------------------------------------
   [#"^When I clamp a large tool result$"
    (fn [] (swap! ctx assoc :result
                  (clamp/clamp-result {:status :ok :exit 0
                                       :stdout (apply str (repeat 5000 "x"))
                                       :stderr ""} 100)))]
   [#"^Then the result keeps its status and exit$"
    (fn [] (assert! (and (= :ok (:status (:result @ctx))) (= 0 (:exit (:result @ctx))))
                    "clamping altered the tool's status or exit"))]
   [#"^When I clamp the same large result twice$"
    (fn [] (let [r (clamp/clamp-result {:status :ok :exit 0
                                        :stdout (apply str (repeat 5000 "x"))
                                        :stderr ""} 100)]
             (swap! ctx assoc :twice [(clamp/clamp-result r 100) r])))]
   [#"^Then clamping is idempotent$"
    (fn [] (assert! (= (first (:twice @ctx)) (second (:twice @ctx)))
                    "clamping a result twice changed it"))]])
