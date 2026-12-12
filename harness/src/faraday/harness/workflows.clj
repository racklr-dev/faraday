;; faraday.harness.workflows — the workloads runner: faraday's workflow commands
;; over mycelium's own engine, not a parallel substrate.
;;
;; A workflow IS a mycelium manifest (D5): {:cells {ref id} :pipeline [ref ...]},
;; each id a registered cell, the pipeline's first entry the cell named :start.
;; Running one is mycelium's run-workflow; halting and resuming are mycelium's
;; :mycelium/halt and resume-compiled; the status reading is mycelium CLI's own
;; (an error wins, then a halt, then ok).
;;
;; What faraday adds is the read model the console already has. A run's trace
;; becomes the workflow-state faraday.mycelium/workflow-state->board projects into
;; a :workflows row, so the Workflows tab shows a real run instead of a
;; placeholder.
;;
;; This lives in the harness because that is where mycelium.core resolves (the
;; mycelium module and harness both declare it; board does not) and where the
;; run_workflow tool already is. It reaches no board: the run is recorded through
;; a callback, so the board's track-workflow! is one caller among several and a
;; test can pass a fake.
(ns faraday.harness.workflows
  (:require [mycelium.core :as myc]))

;; -- the manifest ------------------------------------------------------------

(defn manifest?
  "A mycelium manifest (D5): :cells maps refs to registered cell ids, :pipeline
  is a non-empty vector of those refs, and its first entry is :start — the cell
  a run enters at. Total: anything else is false, so a malformed manifest is
  refused here rather than failing inside mycelium."
  [m]
  (and (map? m)
       (map? (:cells m)) (seq (:cells m))
       (vector? (:pipeline m)) (seq (:pipeline m))
       (= :start (first (:pipeline m)))
       (every? (fn [r] (contains? (:cells m) r)) (:pipeline m))))

;; -- the run, read the way mycelium reads it ---------------------------------

(defn- status-of
  "The status mycelium's own CLI derives from a result: an error wins, then a
  halt, then ok."
  [result]
  (cond
    (:error result) :error
    (:mycelium/halt result) :halted
    :else :ok))

(defn run->state
  "PURE: one mycelium run result -> the faraday workflow-state that
  faraday.mycelium/workflow-state->board projects into a :workflows row.
  :thread-id keys the row; :status is mycelium's reading of the result;
  :pending-name is the cell the run stopped on — the halt's cell, else the last
  traced one; :turns counts the trace; :resume carries mycelium's resume state so
  a halted run can be continued; :last-decision carries the error when it failed.
  Total: a nil result is a run that has not landed yet."
  [manifest result thread-id]
  (if (nil? result)
    ;; the run has been started but nothing has landed: the tab should read that,
    ;; not a success it has not seen
    {:thread-id thread-id :manifest manifest :status :running
     :pending-name nil :turns 0 :resume nil :last-decision nil}
    (let [result (or result {})
          trace (vec (or (:mycelium/trace result) []))
          halt (:mycelium/halt result)
          stopped (or (:cell halt) (:cell-id (peek trace)))]
      {:thread-id thread-id
       :manifest manifest
       :status (status-of result)
       :pending-name stopped
       :turns (count trace)
       :resume (:mycelium/resume result)
       :last-decision (when-let [e (:error result)] {:error e})})))

(defn start!
  "Run a manifest through mycelium and record the run where the Workflows tab
  reads it. `record!` receives (manifest state) — the board's track-workflow! is
  the natural one, and a test can pass a fake. `opts` are :thread-id (the row's
  key, minted when absent) and :input (the run's initial data).

  The run is mycelium's: run-workflow-async, so a long workflow does not hold the
  caller, and the finished result is recorded through run->state. Halting and
  resuming a run in flight are mycelium's :mycelium/halt and resume-compiled;
  this seam records what they produced."
  [manifest record! & {:keys [thread-id input]}]
  {:pre [(manifest? manifest) (fn? record!)]}
  (let [tid (or thread-id (str "wf-" (System/nanoTime)))]
    ;; record the run the moment it starts: the tab should show it arriving, not
    ;; only once it finishes
    (record! manifest (run->state manifest nil tid))
    (let [fut (myc/run-workflow-async manifest {} (or input {}))]
      (future
        (let [result (try @fut (catch Throwable t {:error (ex-message t)}))]
          (record! manifest (run->state manifest result tid))))
      {:thread-id tid :future fut})))

(defn resume!
  "Continue a halted run: mycelium's resume-compiled over the result that halted
  (:mycelium/resume is the state it needs), with merge-data folded in before the
  run continues. Returns mycelium's result, halted or not."
  [compiled resources halted-result merge-data]
  (myc/resume-compiled compiled resources halted-result merge-data))
