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
  (:require [mycelium.core :as myc]
            [mycelium.cell :as mcell]
            [faraday.mycelium.store :as store]))

;; -- the manifest ------------------------------------------------------------

(def manifest?
  "A mycelium manifest (D5). faraday.mycelium.store owns the definition — the
  store and the runner must agree on what one is — and this re-exports it so the
  runner's callers keep one name."
  store/manifest?)

;; -- the run, read the way mycelium reads it ---------------------------------

(def run->state
  "One mycelium run result -> the workflow-state the board projects.
  faraday.mycelium.store owns the projection: the console drives a run too and
  may not require the harness, so the rule lives where both can reach it."
  store/run->state)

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

;; -- the default workflow: task-chart burndown -------------------------------
;;
;; The workflow faraday ships registered: burn down the task chart. The cell
;; takes the board's tasks and returns the burndown readout — done vs open,
;; per-status bars — so the Workflows tab and run_workflow have a real, named
;; workflow from a fresh checkout, not a placeholder.

(mcell/defcell :faraday/task-burndown
  {:doc "Task-chart burndown: given the board's tasks, report done vs open and a per-status bar chart."
   :input {:tasks [map]}}
  (fn [{:keys [tasks]}]
    (let [ts (vec (or tasks []))
          done (count (filter #(= :done (:status %)) ts))
          open (count (filter #(not= :done (:status %)) ts))
          bars (fn [n] (apply str (repeat n "█")))]
      {:lines (conj (mapv (fn [[s n]] (str (name s) " " (bars n) " " n))
                          (frequencies (map :status ts)))
                    (str "burndown: " done " done / " open " open"))})))

(def burndown-manifest
  "The default workflow's manifest: one cell, :start named."
  {:cells {:start :faraday/task-burndown}
   :pipeline [:faraday/task-burndown]})

(def default-workflows
  "The workflows faraday registers out of the box, name -> manifest. The
  Workflows tab lists these; run_workflow takes their manifests."
  {:burndown burndown-manifest})
