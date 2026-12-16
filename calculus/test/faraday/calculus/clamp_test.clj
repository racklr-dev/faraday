;; faraday.calculus.clamp test: the hard block on large reads. clamp-text
;; truncates an oversized tool-result text to the limit and appends a
;; pagination / line-numbered-read hint; clamp-result does that to a
;; run_shell-shaped result's text fields while preserving :status/:exit. Both
;; are pure — the limit is passed explicitly. Hermetic, no stores.
;; Run: cd calculus && jolt run test/faraday/calculus/clamp_test.clj
(ns faraday.calculus.clamp-test
  (:require [faraday.calculus.clamp :as c]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true [label got] (check label true (boolean got)))

;; -- default-limit ---------------------------------------------------------------
(check "default limit is ~5 KB" 5192 c/default-limit)

;; -- clamp-text ------------------------------------------------------------------
(check "small text passes through verbatim"
       "hi" (:text (c/clamp-text "hi" 100)))
(check "empty text is empty" "" (:text (c/clamp-text "" 100)))
(check "text at the limit is not truncated" false (:truncated? (c/clamp-text "abc" 3)))

(let [r (c/clamp-text (apply str (repeat 5000 "x")) 100)]
  (check "oversized text is truncated" true (:truncated? r))
  (check "truncated :shown is the limit" 100 (:shown r))
  (check "truncated :total is the full length" 5000 (:total r))
  (check "the head is preserved" (apply str (repeat 100 "x")) (subs (:text r) 0 100))
  (check-true "the hint suggests a line-numbered read" (re-find #":start 1 :end 200" (:text r)))
  (check-true "the hint suggests a shell line range" (re-find #"sed -n" (:text r)))
  (check-true "the hint says the read was truncated" (re-find #"read truncated" (:text r))))

(check "clamp-text never grows under-limit text"
       50 (count (:text (c/clamp-text (apply str (repeat 50 "y")) 100))))

;; -- clamp-result ------------------------------------------------------------------
(let [r (c/clamp-result {:status :ok :exit 0 :stdout "small" :stderr ""} 100)]
  (check "small result is untouched" nil (:truncated? r))
  (check "small result stdout intact" "small" (:stdout r)))

(let [r (c/clamp-result {:status :ok :exit 0
                         :stdout (apply str (repeat 70000 "x"))
                         :stderr (apply str (repeat 70000 "y"))} 100)]
  (check "oversized result is marked truncated" true (:truncated? r))
  (check-true "stdout is clamped under the limit" (< (count (:stdout r)) 70000))
  (check-true "stderr is clamped under the limit" (< (count (:stderr r)) 70000))
  (check "status survives" :ok (:status r))
  (check "exit survives" 0 (:exit r)))

;; the :error field is clamped too
(let [r (c/clamp-result {:status :error :exit 1 :error (apply str (repeat 70000 "e"))} 100)]
  (check "error field is clamped" true (:truncated? r))
  (check-true "error is under the limit" (< (count (:error r)) 70000)))

;; idempotent: a second pass leaves an already-truncated result untouched
(let [r (c/clamp-result {:status :ok :exit 0 :stdout (apply str (repeat 70000 "x")) :stderr ""} 100)]
  (check "clamp-result is idempotent" r (c/clamp-result r 100)))

;; nil-safe
(check "nil result passes through" nil (c/clamp-result nil 100))

;; the default limit is honoured when passed in
(check "default-limit truncates a large result"
       true (:truncated? (c/clamp-result {:status :ok :exit 0
                                          :stdout (apply str (repeat 70000 "x"))
                                          :stderr ""} c/default-limit)))

(println "clamp_test: all green")
