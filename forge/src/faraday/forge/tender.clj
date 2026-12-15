;; faraday.forge.tender — stand up X agents that tend the forest.
;;
;; The taskboard and the forge are one rail: a tender pulls open tasks off the
;; board, claims them (status + assignee), runs each through the same honest
;; spine the CLI runs (faraday.harness.run/run-task! — hooks, hook_runs, the
;; expected-subset-ran invariant), and closes it done or blocked. N tenders
;; pull from one queue, so X is just the agent count. Events are the runs
;; themselves: every tendered task lands hook_runs rows and a ledger thread.
(ns faraday.forge.tender
  (:require [faraday.harness :as h]
            [faraday.harness.run :as run]))

(defn tend-one!
  "Claim one task for agent-id and run it end to end. Returns the run summary
  with :task and :agent. green? -> done, else blocked."
  [root task-id agent-id]
  (let [hd (h/new-harness {:path (str root "/.faraday/harness.db")})
        _ (h/task-set-status! hd task-id "in_progress")
        summary (run/run-task! root task-id)
        status (if (:green? summary) "done" "blocked")]
    (h/task-set-status! hd task-id status)
    (assoc summary :task task-id :agent agent-id :status status)))

(defn tend!
  "Stand up :agents tenders (default 1) over the project's open tasks and run
  them. :once? returns after one drain; otherwise polls every :sleep-ms (default
  5000) until :stop? or the board is empty and :idle-exits? Returns
  {:tended n :results [..]}.

  :status filters the board (default \"open\"); :stop? is a fn of no args."
  [root & {:keys [agents once? sleep-ms status idle-exits? stop?]
           :or {agents 1 sleep-ms 5000 status "open" idle-exits? true}}]
  (let [hd (h/new-harness {:path (str root "/.faraday/harness.db")})
        proj (h/project-by-root hd root)
        queue (atom (mapv :id (h/task-list hd (:id proj) :status status)))
        results (atom [])
        tenders (mapv
                 (fn [i]
                   (future
                     (loop []
                       (let [taken (atom nil)]
                         (swap! queue (fn [q] (when (seq q) (reset! taken (first q)) (subvec q 1))))
                         (let [id @taken]
                         (cond
                           id (do (swap! results conj (tend-one! root id (str "tender-" i)))
                                  (recur))
                           (and (not once?) (not (stop?)) (or (seq @queue) (not idle-exits?)))
                           (do (Thread/sleep sleep-ms)
                               (reset! queue (mapv :id (h/task-list hd (:id proj) :status status)))
                               (recur))
                           :else nil))))))
                 (range agents))]
    (doseq [f tenders] @f)
    {:tended (count @results) :results @results}))
