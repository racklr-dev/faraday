;; faraday.exit-log-test — exit hygiene: the reason every faraday process leaves
;; behind in ~/.cache/faraday/exit.log. Pins the line shape, the append
;; semantics and the install seam. Run:
;;   cd harness && jolt run test/faraday/exit_log_test.clj
(ns faraday.exit-log-test
  (:require [clojure.string :as str]
            [faraday.harness.exit-log :as exit-log]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- the line shape -----------------------------------------------------------
(check "the exit line carries epoch, pid, command, reason"
       true
       (boolean (re-find #"^[0-9]+ ([0-9]+|\?) chat chat quit$"
                         (str/trim (exit-log/exit-line "chat" "chat quit")))))
(check "unknown pid and command print as ?, unknown reason"
       true
       (boolean (re-find #"\? \? unknown$" (str/trim (exit-log/exit-line nil nil)))))

;; -- append semantics ---------------------------------------------------------
(let [p (str (java.io.File/createTempFile "faraday-exit-unit" ".log"))]
  (exit-log/log-exit! p "run" "first")
  (exit-log/log-exit! p "run" "second")
  (check "two exits leave two lines, appended in order"
         ["run first" "run second"]
         (map #(str/join " " (drop 2 (str/split % #"[ ]+")))
              (str/split-lines (slurp p)))))

;; -- install registers the hook without throwing ------------------------------
(let [p (str (java.io.File/createTempFile "faraday-exit-install" ".log"))]
  (check "install! registers the shutdown hook" true (some? (exit-log/install! p "unit"))))

(println "ALL PASS exit_log_test")
