;; note health / negative reward (P6): operator intervention demotes, then
;; disables, a repeatedly-corrected improvement note; disabled notes no longer
;; ride the request. clojure.test deftest vars so spec/self.feature can name
;; them with @covered-by-test.
(ns faraday.self-test
  (:require [faraday.harness.self :as self]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

(deftest a-fresh-note-is-active
  (is (self/active-improvement? {:status :active})))

(deftest quench-demotes-then-disables
  (let [n (-> {:health -2 :status :active} (self/quench-note "kept correcting the same claim"))]
    (is (= :disabled (:status n)))
    (is (str/includes? (:disabled-reason n) "correcting"))))

(deftest repeated-quenches-disable-the-note
  (let [root (str (System/getProperty "java.io.tmpdir") "/self-test-" (System/nanoTime))
        note (self/add-improvement! root {:summary "always egress github.com" :pathway "curl first"})
        _ (dotimes [_ (Math/abs (long self/quench-threshold))]
            (self/quench-improvement! root (:id note) "operator overrode"))]
    (is (= :disabled (:status (self/show-improvement root (:id note)))))
    (is (not-any? #(str/includes? % "egress github.com")
                  (self/improvement-summaries root)))))
