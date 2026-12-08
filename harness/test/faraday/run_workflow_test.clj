;; faraday.run-workflow-test — Band A's third deliverable: the :run-workflow
;; tool behind interpret's existing :tool-call seam (D3). Registers two cells in
;; this namespace (cells are ordinary defmethod cell-spec's, D5), then drives
;; tools/run-workflow with an EDN manifest, asserting the pipeline computes and
;; the tool returns the run_shell result shape the turn loop already consumes.
(ns faraday.run-workflow-test
  (:require [faraday.harness.tools :as tools]
            [mycelium.cell :as cell]
            [clojure.test :refer [deftest is]]
            [clojure.string :as str]))

;; the cells the test workflow composes: double x, then add ten (the same
;; shape as the gate's math cells, but registered here so the test is
;; self-contained — a workflow references cells by :id, defined in ordinary
;; namespaces, not by wiring code into the manifest).
(defmethod cell/cell-spec :wf-test/double [_]
  {:id :wf-test/double
   :handler (fn [_resources data] (assoc data :result (* 2 (:x data))))
   :schema {:input [:map [:x :int]] :output [:map [:result :int]]}})

(defmethod cell/cell-spec :wf-test/add-ten [_]
  {:id :wf-test/add-ten
   :handler (fn [_resources data] (assoc data :result (+ 10 (:result data))))
   :schema {:input [:map [:result :int]] :output [:map [:result :int]]}})

(deftest run-workflow-tool-computes-a-pipeline
  (let [r (tools/run-workflow
           {:manifest {:cells {:start :wf-test/double :add :wf-test/add-ten}
                       :pipeline [:start :add]}
            :input {:x 5}})]
    (is (= :ok (:status r)))
    (is (zero? (:exit r)))
    (is (= 20 (get-in r [:result :result]))
        "double(5)=10 then add-ten -> 20, the cell output keyed :result")
    (is (true? (:progress? r)) "a workflow run advances the goal, not read-only")
    (is (= #{:wf-test/double :wf-test/add-ten}
           (set (map :cell-id (get-in r [:result :mycelium/trace]))))
        "the trace names both cells")))

(deftest run-workflow-tool-rejects-a-malformed-manifest
  (let [r (tools/run-workflow {:manifest {:pipeline [:start]} :input {:x 1}})]
    (is (= :error (:status r)))
    (is (str/includes? (:stderr r) "run_workflow")
        "the error names the tool")))

(def summary (clojure.test/run-tests 'faraday.run-workflow-test))
(println "run_workflow_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))
