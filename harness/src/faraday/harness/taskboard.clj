;; faraday.harness.taskboard - the task-board parsing + row rendering pulled out
;; of faraday.harness.chat (Edit 4 chat half, de-composition): the canonical
;; board columns, the /task rest-text parser, and the pure row renderers the
;; /board and /task dialogs use. All pure over task maps and strings.
(ns faraday.harness.taskboard
  (:require [clojure.string :as str]))

(def task-board-statuses
  "The canonical board columns, in order, for /board and the boot context."
  ["open" "in_progress" "blocked" "backlog" "done" "cancelled"])

(defn parse-task-line
  "Parse the /task rest text into {:sub .. :positional [..] :flags {..}}.
  --k v and --k=v are collected as keyword flags (the task flag set: priority,
  scope, body, status, epic, assignee, dedup-key); bare tokens accumulate, the
  first being the subcommand. A blank line -> :sub nil (the shell defaults it
  to list). Pure, so tests pin the flag/positional split."
  [line]
  (let [line (str/trim (str line))]
    (if (str/blank? line)
      {:sub nil :positional [] :flags {}}
      (loop [tokens (str/split line #"\s+")
             pos []
             flags {}]
        (if (empty? tokens)
          {:sub (first pos) :positional (vec (rest pos)) :flags flags}
          (let [t (first tokens)
                more (next tokens)]
            (cond
              (and (str/starts-with? t "--") (str/includes? t "="))
              (let [[k v] (str/split (subs t 2) #"=" 2)]
                (recur more pos (assoc flags (keyword k) v)))

              (str/starts-with? t "--")
              (let [k (keyword (subs t 2))]
                (if (seq more)
                  (recur (next more) pos (assoc flags k (first more)))
                  (recur more pos (assoc flags k true))))

              :else
              (recur more (conj pos t) flags))))))))

(defn task-row
  "One task as a dialog row: the title labels the row; the value carries the
  id, priority and status. Pure over the task map."
  [t]
  {:label (str (:title t))
   :value (str (:id t) "  [" (or (:priority t) "normal") "]  " (or (:status t) ""))
   :task-id (:id t)})

(defn board-rows
  "Dialog rows for /board: every task in canonical column order, so the sheet
  reads as a kanban grouped by status. Pure over the task list."
  [tasks]
  (let [order (zipmap task-board-statuses (range))]
    (->> tasks
         (sort-by (fn [t] [(get order (:status t) 99) (or (:priority t) "normal") (:title t)]))
         (mapv task-row))))

(defn task-detail-rows
  "Dialog rows for /task show: one row per key field, body/manifest clipped.
  Pure over the task map."
  [t]
  (let [clip (fn [s n] (let [s (str s)] (if (> (count s) n) (str (subs s 0 n) "…") s)))]
    (vec
     (concat
      [{:label "id" :value (str (:id t))}
       {:label "title" :value (str (:title t))}
       {:label "status" :value (str (:status t))}
       {:label "priority" :value (str (:priority t))}]
      (when (:scope_id t) [{:label "scope" :value (str (:scope_id t))}])
      (when (:epic_id t) [{:label "epic" :value (str (:epic_id t))}])
      (when (:assignee t) [{:label "assignee" :value (str (:assignee t))}])
      (when (seq (str (:body t))) [{:label "body" :value (clip (:body t) 64)}])
      (when (:manifest t) [{:label "manifest" :value (clip (pr-str (:manifest t)) 64)}])))))

;; -- pure: undo/redo (branch rewind) ------------------------------------------
;; /undo moves the last user turn — the final :user entry and everything after
;; it (the assistant answer plus any tool calls/results) — onto a :redo stack;
;; /redo returns to that branch by popping it back. A new message clears the
;; :redo stack (the abandoned branch is gone), the same contract an editor's
;; undo/redo keeps.
