;; faraday.harness.gates — the finalization-gate counts/predicates under writ.
(ns faraday.gates-spec
  (:require [faraday.harness.gates :as g]))

(ann unfinished-count [Any Any -> Any])
(ann todo-clear? [Any -> Any])

(spec faraday.harness.gates {:require :tested}

  (law unfinished-excludes-current
    (= 1 (g/unfinished-count [{:id 1 :status "open"} {:id 2 :status "in_progress"}] 1)))

  (law unfinished-counts-open-and-in-progress
    (= 2 (g/unfinished-count [{:id 1 :status "open"} {:id 2 :status "in_progress"} {:id 3 :status "done"}] nil)))

  (law todo-clear-passes-at-zero
    (= :pass (:verdict (g/todo-clear? {}))))

  (law todo-clear-nudges-when-unfinished
    (= :nudge (:verdict (g/todo-clear? {:unfinished-count 3})))))
