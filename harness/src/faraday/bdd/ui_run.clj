;; faraday.bdd.ui-run — run only the @ui features (TUI + console web) against
;; faraday.bdd.ui-steps, bypassing the full steps table. Usage:
;;   jolt run -m faraday.bdd.ui-run [spec-dir]
(ns faraday.bdd.ui-run
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [tbd :as g]
            [faraday.bdd.ui-steps :as ui-steps]))

(defn -main [& args]
  (let [dir (or (first args) "../spec")
        features (->> (io/file dir)
                      file-seq
                      (filter #(.isFile ^java.io.File %))
                      (filter #(str/ends-with? (.getName ^java.io.File %) ".feature"))
                      (map g/parse-feature)
                      (filter #(some #{"ui"} (:tags %))))] 
    (doseq [f features]
      (println (str "Feature: " (:feature f)))
      (doseq [s (:scenarios f)]
        (println (str "  Scenario: " (:name s)))
        (doseq [st (:steps s)]
          (let [r (g/run-step ui-steps/defs (:text st))]
            (println (str "    " (name (:status r)) " " (:text st)))
            (when (= :fail (:status r)) (println (str "      FAIL: " (:error r))))))))
    (shutdown-agents)
    (System/exit 0)))
