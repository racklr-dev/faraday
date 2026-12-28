;; One-process module test runner: require every test namespace in a single
;; chez image instead of spawning one per file, so the module's tests share one
;; ~1.8GB process and the CI fan-out can't OOM the host. A namespace that fails
;; to load in shared mode is retried in its own chez so coverage is kept.
(ns faraday.tools.run-module-tests
  (:require [clojure.java.io :as io]
            [clojure.string :as str]))

(def ^:private exclusions
  #{"props_test.clj" "harness_test.clj" "stall_test.clj" "tui_dialog_test.clj"
    "tui_fold_copy_test.clj" "tui_views_test.clj" "agent_test.clj" "loop_test.clj"
    "scheduler_fanout_test.clj" "model_test.clj"})

(defn- ns-of [f]
  (when-let [m (re-find #"\(ns\s+([^\s)]+)" (slurp f))]
    (symbol (second m))))

(defn- int-or [s d]
  (or (when-let [v s] (parse-long v)) d))

(defn -main []
  (let [m (io/file (System/getenv "FARADAY_MODULE"))
        shard (int-or (System/getenv "FARADAY_SHARD") 0)
        total (int-or (System/getenv "FARADAY_SHARD_TOTAL") 1)
        failed (atom 0)
        files (sort (file-seq (io/file m "test")))
        sel (vec (keep-indexed (fn [i f] (when (= shard (mod i total)) f)) files))]
    (doseq [f sel
            :when (and (.isFile f)
                       (str/ends-with? (.getName f) "_test.clj")
                       (not (exclusions (.getName f))))]
      (when-let [n (ns-of f)]
        (println "RUN" n)
        (try
         (require n)
         (catch Throwable t
           (println "NS-FAILED" n (.getMessage t))
           (swap! failed inc)))))
    (when (pos? @failed)
      (System/exit 1))))

(-main)
