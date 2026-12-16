;; faraday.harness.writ-mycelium — the bridge proof: a writ behaviour graph
;; run as a mycelium workflow. The graph is the one from writ's graph macro
;; docstring (parse-request -> validate-session -> fetch-profile); the step
;; fns are plain data-map fns. The laws would live in a writ spec over these
;; fns; this test proves the routing half: outcomes pick edges, non-step
;; targets end the run at :end, and the trace names the cells taken.
(ns faraday.writ-mycelium-test
  (:require [faraday.harness.writ-mycelium :as wm]
            [mycelium.core :as myc]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(def graph
  [[:parse-request    {:ok :validate-session :bad :error}]
   [:validate-session {:authorized :fetch-profile :unauthorized :error}]
   [:fetch-profile    {:found :done :not-found :error}]])

(def steps
  {:parse-request    {:fn (fn [d] (if (string? (:url d))
                                    [:ok (assoc d :session :s1)]
                                    [:bad nil]))}
   :validate-session {:fn (fn [d] (if (= :s1 (:session d))
                                    [:authorized d]
                                    [:unauthorized nil]))}
   :fetch-profile    {:fn (fn [d] (if (:profile d)
                                    [:found d]
                                    [:not-found nil]))}})

(wm/register! steps)
(def m (wm/manifest graph steps :parse-request))

;; A well-formed url runs the whole graph and ends at the :not-found outcome.
(let [r (myc/run-workflow m {} {:url "https://x"})
      ids (mapv :cell-id (:mycelium/trace r))]
  (check "full run outcome" :not-found (:outcome r))
  (check "full run visits every cell"
         [:writ-step/parse-request :writ-step/validate-session :writ-step/fetch-profile] ids))

;; A bad url stops at the first step: :bad is not a step, so the edge ends
;; the run and no later cell is visited.
(let [r (myc/run-workflow m {} {:url 42})
      ids (mapv :cell-id (:mycelium/trace r))]
  (check "bad-url outcome" :bad (:outcome r))
  (check "bad-url stops at entry" [:writ-step/parse-request] ids))

(println "ALL WRIT-MYCELIUM BRIDGE TESTS PASSED")
