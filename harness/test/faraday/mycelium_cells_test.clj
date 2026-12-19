;; faraday.mycelium-cells-test — the command-backed cell registry tools: the
;; pure seams, the bounded thread-free runner, persistence + boot reload, the
;; tool surface, and an end-to-end manifest run. Hermetic: a temp project root,
;; no network, no KVM.
(ns faraday.mycelium-cells-test
  (:require [faraday.harness.mycelium-cells :as mc]
            [faraday.harness.tools :as tools]
            [faraday.harness.workflow-tools :as wt]
            [mycelium.cell :as cell]
            [mycelium.core :as myc]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]))

(def root (str (System/getProperty "java.io.tmpdir") "/faraday-mycelium-cells-" (System/nanoTime)))
(.mkdirs (java.io.File. root))

;; a script fixture under the root: writes its argument to stdout
(def script (io/file root "probe.sh"))
(spit script "#!/bin/sh\necho '{\"status\":\"up\"}'\n")
(.setExecutable script true true)

;; -- the pure seams ----------------------------------------------------------

(deftest body-problems-names-every-shape
  (is (empty? (mc/body-problems {:command "echo hi"})) ":command is well-formed")
  (is (empty? (mc/body-problems {:script "probe.sh"})) ":script is well-formed")
  (is (empty? (mc/body-problems {:value {:a 1}})) ":value is well-formed")
  (is (= :body-missing (:problem (first (mc/body-problems {})))) "no body at all")
  (is (= :body-conflict (:problem (first (mc/body-problems {:command "x" :value {:a 1}}))))
      "two bodies at once is a conflict")
  (is (= :body-bad-command (:problem (first (mc/body-problems {:command ""}))))
      "a blank command is bad")
  (is (= :body-bad-script (:problem (first (mc/body-problems {:script 7}))))
      "a non-string script is bad")
  (is (= :body-bad-value (:problem (first (mc/body-problems {:value [1]}))))
      "a non-map value is bad")
  (is (= :body-not-a-map (:problem (first (mc/body-problems "echo")))) "a non-map body"))

(deftest def-problems-catches-every-field
  (is (empty? (mc/def-problems {:id :mc-test/ok :body {:value {:a 1}}})) "a complete def")
  (is (empty? (mc/def-problems {:id :mc-test/ok :body {:value {}} :doc "d" :timeout-ms 100}))
      "doc + timeout are fine")
  (is (= :bad-id (:problem (first (mc/def-problems {:id "mc-test/x" :body {:value {}}}))))
      "a string id is not a keyword")
  (is (= :bad-body (:problem (first (mc/def-problems {:id :mc-test/x :body {}})))) "an empty body")
  (is (= :bad-doc (:problem (first (mc/def-problems {:id :mc-test/x :body {:value {}} :doc 7}))))
      "a non-string doc")
  (is (= :bad-timeout (:problem (first (mc/def-problems {:id :mc-test/x :body {:value {}} :timeout-ms 0}))))
      "a zero timeout")
  (is (= :not-a-map (:problem (first (mc/def-problems :nope)))) "a non-map def")
  (is (string? (mc/problem-message {:message "x"})) "the tool surface gets a message")
  (is (string? (mc/problem-message {:problem :weird})) "even an unknown problem reads"))

(deftest parse-output-reads-json-then-edn
  (is (= {:status "up" :n 1} (mc/parse-output "{\"status\": \"up\", \"n\": 1}"))
      "JSON keywordizes its keys — what a probe prints")
  (is (= {:status :up} (mc/parse-output "{:status :up}")) "an EDN map literal")
  (is (nil? (mc/parse-output "[1 2 3]")) "a JSON array is not data")
  (is (nil? (mc/parse-output "just words")) "non-JSON, non-EDN is nil")
  (is (nil? (mc/parse-output "")) "empty stdout is nil"))

(deftest outcome-for-priority
  (is (= :timeout (mc/outcome-for {:outcome :ok} true 0)) "a killed body is :timeout first")
  (is (= :down (mc/outcome-for {:outcome :down} false 0)) "the parsed output's own outcome wins")
  (is (= :ok (mc/outcome-for nil false 0)) "exit 0 is :ok")
  (is (= :fail (mc/outcome-for nil false 3)) "a nonzero exit is :fail"))

(deftest merge-run-result-facts-win
  (let [m (mc/merge-run-result {:keep 1} {:keep 2 :extra 3} false 0 "out")]
    (is (= 2 (:keep m)) "parsed output merges over the data")
    (is (= 3 (:extra m)) "parsed keys ride the data")
    (is (= 0 (:exit m)) "the run's exit rides")
    (is (= "out" (:stdout m)) "the raw stdout rides"))
  (is (= 0 (:exit (mc/merge-run-result {:exit 99} {} false 0 nil)))
      "the run's facts survive a collision with the output's keys")
  (is (= :custom (:outcome (mc/merge-run-result {} {:outcome :custom} false 0 nil)))
      "a probe's own :outcome is what dispatch routes on")
  (is (= :ok (:outcome (mc/merge-run-result nil nil false 0 nil)))
      "nil data still gets the facts")
  (let [m (mc/merge-run-result {} nil true nil "partial")]
    (is (nil? (:exit m)) "a killed body has no exit")
    (is (= "partial" (:stdout m)) "partial output is kept")
    (is (= :timeout (:outcome m)) "a killed body's outcome is :timeout")))

(deftest missing-cell-ids-names-the-unregistered
  (is (= [:a/one :a/two]
         (mc/missing-cell-ids {:cells {:start :a/one :other {:id :a/two}}} [:a/known]))
      "bare refs and map refs both read, unregistered ones named")
  (is (empty? (mc/missing-cell-ids {:cells {:start :a/one}} [:a/one :a/two]))
      "a fully registered manifest has none missing")
  (is (empty? (mc/missing-cell-ids nil [])) "a nil manifest reads empty"))

;; -- the runner ----------------------------------------------------------------

(deftest run-body-captures-exit-and-both-streams
  (let [r (mc/run-body root {:command "echo out; echo err 1>&2; exit 3"} :timeout-ms 5000)]
    (is (= 3 (:exit r)) "the body's exit code")
    (is (= "out\n" (:stdout r)) "stdout captured")
    (is (= "err\n" (:stderr r)) "stderr captured")
    (is (false? (:timed-out? r)) "well within the deadline")))

(deftest run-body-kills-at-the-deadline
  (let [t0 (System/currentTimeMillis)
        r (mc/run-body root {:command "sleep 30"} :timeout-ms 200)
        elapsed (- (System/currentTimeMillis) t0)]
    (is (true? (:timed-out? r)) "a body past its deadline is timed out")
    (is (nil? (:exit r)) "a killed body has no exit code")
    (is (< elapsed 5000) "the kill is prompt — the workflow never hangs on the body")))

(deftest run-body-runs-scripts-in-the-root
  (let [r (mc/run-body root {:script "probe.sh"} :timeout-ms 5000)]
    (is (= 0 (:exit r)) "an executable script runs")
    (is (= "{\"status\":\"up\"}\n" (:stdout r)) "its stdout is the body's"))
  (let [r (mc/run-body root {:command "pwd"} :timeout-ms 5000)]
    (is (= (str root "\n") (:stdout r)) "the body's cwd is the project root"))
  (is (thrown? Exception (mc/run-body root {:script "no-such-script.sh"}))
      "a missing script throws at the door")
  (let [noexec (io/file root "noexec.sh")]
    (spit noexec "#!/bin/sh\necho hi\n")
    (is (thrown? Exception (mc/run-body root {:script "noexec.sh"}))
        "a non-executable script throws — chmod +x it")))

;; -- registration + persistence + boot reload -----------------------------------

(deftest register-persists-and-registers
  (let [r (mc/tool-cell-register root {:cell "mc-test/probe" :doc "the probe"
                                       :body {:script "probe.sh"}})]
    (is (= :ok (:status r)) "the tool registers")
    (is (some? (cell/get-cell :mc-test/probe)) "the live registry resolves the id")
    (let [f (mc/persisted-path root :mc-test/probe)]
      (is (.exists f) "the definition persists under .faraday/mycelium-cells")
      (is (= {:id :mc-test/probe :doc "the probe" :body {:script "probe.sh"}}
             (read-string (slurp f))) "the persisted def round-trips"))))

(deftest register-rejects-bad-defs
  (is (= :error (:status (mc/tool-cell-register root {:body {:value {}}})))
      "no :cell is an error")
  (is (= :error (:status (mc/tool-cell-register root {:cell "mc-test/x" :body {}})))
      "an empty body is an error")
  (is (= :error (:status (mc/tool-cell-register root {:cell "mc-test/x"
                                                      :body {:script "gone.sh"}})))
      "a missing script fails at registration, not at first run"))

(deftest handler-merges-the-run-into-the-data
  (mc/tool-cell-register root {:cell "mc-test/handler"
                               :body {:command "echo '{\"n\": 2}'"}})
  (let [spec (cell/get-cell :mc-test/handler)
        m ((:handler spec) nil {:before 1})]
    (is (= 2 (:n m)) "the parsed output merges into the data")
    (is (= 1 (:before m)) "the workflow data survives")
    (is (= 0 (:exit m)) "the run's facts ride")
    (is (= :ok (:outcome m)) "dispatch can route on :outcome")))

(deftest re-register-replaces-and-unregister-removes
  (mc/tool-cell-register root {:cell "mc-test/swap" :body {:command "echo one"}})
  (mc/tool-cell-register root {:cell "mc-test/swap" :body {:command "echo two"}})
  (let [m ((:handler (cell/get-cell :mc-test/swap)) nil {})]
    (is (= "two\n" (:stdout m)) "re-registering replaces the spec"))
  (is (= :ok (:status (mc/tool-cell-unregister root {:cell "mc-test/swap"})))
      "unregister succeeds")
  (is (nil? (cell/get-cell :mc-test/swap)) "the registry drops it")
  (is (not (.exists (mc/persisted-path root :mc-test/swap))) "the file is gone")
  (is (= :error (:status (mc/tool-cell-unregister root {:cell "mc-test/swap"})))
      "unregistering twice is an error"))

(deftest list-registered-marks-persisted
  (mc/tool-cell-register root {:cell "mc-test/listed" :body {:value {:a 1}}})
  (let [row (first (filter #(= :mc-test/listed (:id %)) (mc/list-registered root)))]
    (is (some? row) "the cell is listed")
    (is (true? (:persisted? row)) "and marked persisted"))
  (mc/tool-cell-unregister root {:cell "mc-test/listed"}))

(deftest value-cell-returns-its-value
  (mc/tool-cell-register root {:cell "mc-test/val" :body {:value {:status "ok"}}})
  (let [m ((:handler (cell/get-cell :mc-test/val)) nil {})]
    (is (= "ok" (:status m)) "a value cell's output rides the data")
    (is (= :ok (:outcome m)) "and the outcome is :ok"))
  (mc/tool-cell-unregister root {:cell "mc-test/val"}))

(deftest reload-persisted-reboots-the-registry
  (mc/tool-cell-register root {:cell "mc-test/reload" :body {:command "echo hi"}})
  (cell/remove-cell! :mc-test/reload) ; simulate the process restarting
  (is (nil? (cell/get-cell :mc-test/reload)) "the restart dropped it")
  (let [r (mc/reload-persisted! root (fn [_] nil))]
    (is (some #{:mc-test/reload} (:loaded r)) "boot reloads the persisted cell")
    (is (some? (cell/get-cell :mc-test/reload)) "and the registry resolves it again"))
  (cell/remove-cell! :mc-test/reload)
  ;; a def whose script vanished skips, and its file stays for a fix
  (spit (io/file (mc/cells-dir root) "broken.edn")
        (pr-str {:id :mc-test/broken :body {:script "vanished.sh"}}))
  (let [r (mc/reload-persisted! root (fn [_] nil))]
    (is (nil? (cell/get-cell :mc-test/broken)) "a broken def never registers")
    (is (some (fn [s] (= "broken.edn" (:name s))) (:skipped r)) "the skip is reported")
    (is (.exists (io/file (mc/cells-dir root) "broken.edn")) "the def file stays for a fix"))
  (io/delete-file (io/file (mc/cells-dir root) "broken.edn"))
  (mc/tool-cell-unregister root {:cell "mc-test/reload"}))

(deftest reload-with-no-cells-dir-is-empty
  (let [r (mc/reload-persisted! "/tmp/definitely-not-faraday" (fn [_] nil))]
    (is (empty? (:loaded r)) "no dir reads empty")
    (is (empty? (:skipped r)) "nothing to skip")))

;; -- the tool surface + the run paths ----------------------------------------------

(deftest cell-registry-tool-lists
  (mc/tool-cell-register root {:cell "mc-test/surface" :doc "a surfaced cell"
                               :body {:command "echo hi"}})
  (let [r (tools/dispatch nil root nil "cell_registry" {})]
    (is (= :ok (:status r)) "dispatch reaches the tool")
    (is (re-find #"mc-test/surface" (:stdout r)) "the registered cell is listed")
    (is (re-find #"persisted" (:stdout r)) "and marked persisted"))
  (is (some #(= "cell_register" (:name %)) (tools/all-tool-specs))
      "the catalog folds the tool in")
  (mc/tool-cell-unregister root {:cell "mc-test/surface"}))

(deftest workflow-run-names-the-unregistered-cells
  (let [r (wt/tool-workflow-run nil "/tmp" {:manifest {:cells {:start :mc-test/ghost}
                                                       :pipeline [:start]}})]
    (is (= :error (:status r)) "the run refuses")
    (is (re-find #"mc-test/ghost" (:stderr r)) "the missing id is named")
    (is (re-find #"cell_register" (:stderr r)) "and the error points at the fix")))

(deftest end-to-end-manifest-resolves-the-cell
  (mc/tool-cell-register root {:cell "mc-test/e2e" :doc "end to end"
                               :body {:command "echo '{\"status\":\"up\",\"outcome\":\"ok\"}'"}})
  (let [res (myc/run-workflow {:cells {:start :mc-test/e2e} :pipeline [:start]}
                              {} {:seed 1})]
    (is (= "up" (:status res)) "the probe's JSON merged into the run data")
    (is (= "ok" (:outcome res)) "the body's own verdict is what dispatch routes on")
    (is (= 1 (:seed res)) "the workflow input survives")
    (is (= :mc-test/e2e (:cell-id (first (:mycelium/trace res)))) "the trace names the cell"))
  (mc/tool-cell-unregister root {:cell "mc-test/e2e"}))

;; -- the read-only set fix -------------------------------------------------------

(deftest read-only-tools-are-really-individual
  (is (contains? tools/read-only-tools "read_page") "read_page was merged into a typo string")
  (is (contains? tools/read-only-tools "board") "board too")
  (is (contains? tools/read-only-tools "cell_registry") "the registry listing is read-only"))

(def summary (clojure.test/run-tests 'faraday.mycelium-cells-test))
(println "mycelium_cells_test:" (if (zero? (+ (:fail summary) (:error summary))) "OK" "FAIL"))
(when-not (zero? (+ (:fail summary) (:error summary)))
  (System/exit 1))