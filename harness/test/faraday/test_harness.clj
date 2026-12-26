;; faraday.test-harness — the shared check helpers for the test matrix.
;;
;; ~110 test files each hand-rolled their own (defn check ...) +
;; (System/exit 1); this namespace is the single source. A migrated file
;; requires it and binds the names it already calls:
;;
;;   (require '[faraday.test-harness :as th])
;;   (def check th/check)
;;   (def check-true th/check-true)   ;; or th/check-truthy, see below
;;
;; so every call site and the PASS/FAIL output shape the matrix runner greps
;; for stay byte-identical. Exit semantics are preserved: a failure prints
;; expected/got and exits 1 immediately (each file runs as its own process,
;; so exiting is the file's verdict).
(ns faraday.test-harness)

(defn check
  "PASS when expected = got; otherwise print FAIL + expected/got and exit 1."
  [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn check-true
  "Strict: PASS only when got is exactly true (the majority convention)."
  [label got]
  (check label true got))

(defn check-truthy
  "Truthy: PASS when got is anything but nil/false (the (boolean got)
  convention some files used)."
  [label got]
  (check label true (boolean got)))

(defn done!
  "The per-file completion line, in the shape the matrix greps for."
  [name]
  (println (str name ": all checks passed")))
