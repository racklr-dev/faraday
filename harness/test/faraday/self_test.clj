;; note health / negative reward (P6): operator intervention demotes, then
;; disables, a repeatedly-corrected improvement note; disabled notes no longer
;; ride the request.
(ns jolt.test.self
  (:require [faraday.harness.self :as self]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; pure: quench-note decrements health and disables past the threshold
(check "a fresh note is active" true (self/active-improvement? {:status :active}))
(check "quench once decrements health but stays active" [-1 :active]
       (let [n (self/quench-note {:health 0 :status :active})]
         [(:health n) (:status n)]))
(check "quench past the threshold disables with a reason" true
       (let [n (-> {:health -2 :status :active}
                   (self/quench-note "kept correcting the same claim"))]
         (and (= :disabled (:status n))
              (str/includes? (:disabled-reason n) "correcting"))))
(check "quench-threshold is negative (reward, not a score ceiling)" true
       (neg? self/quench-threshold))

;; the persistence surface: a quenched note stops riding the request
(let [root (str (System/getProperty "java.io.tmpdir") "/self-test-" (System/nanoTime))
      note (self/add-improvement! root {:summary "always egress github.com"
                                        :pathway "curl first"})
      _ (dotimes [_ (Math/abs (long self/quench-threshold))]
          (self/quench-improvement! root (:id note) "operator overrode"))
      summaries (self/improvement-summaries root)]
  (check "a disabled note is omitted from the summaries that ride the request"
         [] (filter #(str/includes? % "egress github.com") summaries)))

(println "ALL SELF TESTS PASSED")
