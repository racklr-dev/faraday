;; faraday.turn-text-test — the deftest proof for faraday.harness.turn/tool-result-text.
(ns faraday.turn-text-test
  (:require [faraday.harness.turn :as turn]
            [clojure.test :refer [deftest is]]))

(deftest tool-result-text-combines-stdout-and-stderr
  (is (= "out\n[stderr]\nerr" (turn/tool-result-text "out" "err"))))

(deftest tool-result-text-stdout-only
  (is (= "out" (turn/tool-result-text "out" ""))))

(deftest tool-result-text-stderr-only
  (is (= "[stderr]\nerr" (turn/tool-result-text "" "err"))))

(deftest tool-result-text-empty
  (is (= "" (turn/tool-result-text "" ""))))
