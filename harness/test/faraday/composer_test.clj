;; faraday.composer-test — hermetic tests for the wrapping composer's math: the
;; rows a draft breaks into, where the caret lands within them, and which rows
;; stay on screen once the draft outgrows the box. The drawing itself needs a
;; terminal, so it is not proved here; faraday.harness.composer's spec reuses
;; glimmer-tui's entry for every part of the editing.
(ns faraday.composer-test
  (:require [clojure.test :refer [deftest is testing]]
            [faraday.harness.composer :as c]))

(def draft "the quick brown fox jumps over the lazy dog and then some more")

(deftest a-long-draft-breaks-into-rows
  (is (= 4 (count (c/wrap draft 20)))
      "a 61-cell draft at 20 cells is four rows")
  (is (= ["the quick brown fox "
          "jumps over the lazy "
          "dog and then some mo"
          "re"]
         (vec (c/wrap draft 20)))
      "each row holds at most the width, and the remainder follows")
  (testing "a wider terminal needs fewer rows"
    (is (= 2 (count (c/wrap draft 40)))))
  (testing "an empty draft is one empty row, never none"
    (is (= [""] (vec (c/wrap "" 20))))))

(deftest the-caret-maps-into-a-row
  (let [v "the quick brown fox jumps over the lazy dog"]
    (is (= [0 0] (c/caret-cell v 20 0)) "at the start")
    (is (= [0 5] (c/caret-cell v 20 5)) "within the first row")
    (is (= [1 5] (c/caret-cell v 20 25)) "past the first row's width")
    (is (= [2 0] (c/caret-cell v 20 60)) "on the third row")
    (testing "an index past the end clamps to the last row, not one past it"
      (is (= 2 (first (c/caret-cell v 20 999)))))))

(deftest the-window-follows-the-tail
  (let [three (vec (c/wrap (apply str (repeat 12 "word ")) 20))
        six   (vec (c/wrap (apply str (repeat 24 "word ")) 20))]
    (is (= 3 (count three)) "the short draft is three rows")
    (testing "fewer rows than the cap shows all of them"
      (is (= three (first (c/visible three 0 5)))))
    (testing "more rows than the cap is capped at the box"
      (is (= 6 (count six)))
      (is (= 5 (count (first (c/visible six 0 5)))))
      (testing "and the caret's row is the first one drawn"
        (is (= (subvec six 1 6) (first (c/visible six 5 5))))))))
