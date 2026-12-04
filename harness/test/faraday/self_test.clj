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

;; pure: penalize-note decrements health and disables past the threshold
(check "a fresh note is active" true (self/active-improvement? {:status :active}))
(check "penalize once decrements health but stays active" [-1 :active]
       (let [n (self/penalize-note {:health 0 :status :active})]
         [(:health n) (:status n)]))
(check "penalize past the threshold disables with a reason" true
       (let [n (-> {:health -2 :status :active}
                   (self/penalize-note "kept correcting the same claim"))]
         (and (= :disabled (:status n))
              (str/includes? (:disabled-reason n) "correcting"))))
(check "disable-threshold is negative (reward, not a score ceiling)" true
       (neg? self/disable-threshold))

;; the persistence surface: a penalized note stops riding the request
(let [root (str (System/getProperty "java.io.tmpdir") "/self-test-" (System/nanoTime))
      note (self/add-improvement! root {:summary "always egress github.com"
                                        :pathway "curl first"})
      _ (dotimes [_ (Math/abs (long self/disable-threshold))]
          (self/penalize-improvement! root (:id note) "operator overrode"))
      summaries (self/improvement-summaries root)]
  (check "a disabled note is omitted from the summaries that ride the request"
         [] (filter #(str/includes? % "egress github.com") summaries)))

(println "ALL SELF TESTS PASSED")
