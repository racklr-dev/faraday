;; faraday.workflows-test — hermetic tests for faraday.harness.workflows: the
;; workloads runner over mycelium's engine. The pure half (manifest?, run->state)
;; is tested over plain data; start! is tested against the real two-cell
;; double/add-ten pipeline faraday.mycelium-gate registers, recording through a
;; fake recorder so nothing reaches a board. The run it asserts is the same one
;; spec/mycelium.feature proves computes to 20 on jolt.
(ns faraday.workflows-test
  (:require [clojure.test :refer [deftest is testing]]
            [faraday.mycelium-gate]
            [faraday.harness.workflows :as wf]))

;; jolt futures run on non-daemon pool threads; flip them daemon so the
;; start! test's deref'd run does not pin process exit
(do (require (quote jolt.host)) (jolt.host/agent-threads-daemon!))

(def manifest
  "The gate's two-cell pipeline: double x, then add ten."
  {:cells {:start :math/double :add :math/add-ten}
   :pipeline [:start :add]})

(deftest a-mycelium-manifest-is-recognised
  (is (wf/manifest? manifest) "the gate's pipeline is a manifest")
  (testing "mycelium's general form is a manifest too — :edges + :dispatches,\n        which the old :pipeline-only check rejected outright"
    (is (wf/manifest? {:id "expense-approval"
                       :cells {:start :expense/validate :categorize :expense/categorize
                               :notify :expense/notify}
                       :edges {:start {:valid :categorize :default :end}
                               :categorize {:default :notify}
                               :notify :end}
                       :dispatches {:start [[:valid (fn [_] true)]]}})))
  (testing "a cell-def map stands in for a bare cell id" 
    (is (wf/manifest? {:cells {:start {:id :math/double}} :pipeline [:start]})))
  (testing "a manifest with no graph at all is not"
    (is (not (wf/manifest? {:cells {:start :math/double}}))))
  (testing "nothing at all is not"
    (is (not (wf/manifest? nil)))
    (is (not (wf/manifest? {})))))

(deftest a-run-is-read-the-way-mycelium-reads-it
  (testing "a run that has not landed is running, not a success"
    (let [st (wf/run->state manifest nil "thr_1")]
      (is (= :running (:status st)))
      (is (= 0 (:turns st)))))
  (testing "a completed run is ok, and its trace counts"
    (let [st (wf/run->state manifest
                            {:mycelium/trace [{:cell-id :math/double}
                                              {:cell-id :math/add-ten}]}
                            "thr_1")]
      (is (= :ok (:status st)))
      (is (= 2 (:turns st)))
      (is (= :math/add-ten (:pending-name st))
          "the run stopped on the last traced cell")))
  (testing "a halted run is halted, stopped on the halt's cell"
    (let [st (wf/run->state manifest
                            {:mycelium/trace [{:cell-id :math/double}]
                             :mycelium/halt {:cell :math/add-ten}
                             :mycelium/resume {:state-id "s2"}}
                            "thr_1")]
      (is (= :halted (:status st)))
      (is (= :math/add-ten (:pending-name st)))
      (is (= {:state-id "s2"} (:resume st))
          "mycelium's resume state is carried, so the run can be continued")))
  (testing "a failed run is an error carrying the failure"
    (let [st (wf/run->state manifest {:error "cell blew up"} "thr_1")]
      (is (= :error (:status st)))
      (is (= {:error "cell blew up"} (:last-decision st))))))

(deftest a-started-run-is-recorded
  (let [seen (atom [])
        r (wf/start! manifest
                     (fn [_manifest st] (swap! seen conj st))
                     {:thread-id "thr_test" :input {:x 5}})]
    (is (= "thr_test" (:thread-id r)))
    (is (= :running (:status (first @seen)))
        "the run is recorded the moment it starts")
    (deref (:future r) 20000 :timeout)
    (loop [i 0]
      (when (and (< i 80) (< (count @seen) 2))
        (Thread/sleep 50)
        (recur (inc i))))
    (let [done (second @seen)]
      (is (= :ok (:status done)) "the real pipeline completes")
      (is (= 2 (:turns done)) "both cells ran")
      (is (= :math/add-ten (:pending-name done))))))
