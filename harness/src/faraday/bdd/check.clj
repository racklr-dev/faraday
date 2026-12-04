;; faraday.bdd.check — run writ over every spec namespace a .feature file
;; names with @covered-by-writ. Thin -main over jolt.gherkin.writ/check!; exits
;; non-zero when any law fails.   Run: make check
(ns faraday.bdd.check
  (:require [clojure.string :as str]
            [jolt.gherkin.writ :as gw]))

(defn -main [& [dir]]
  (let [reports (gw/check! (or dir "spec"))]
    (doseq [[ns r] reports]
      (println (str ns " " (if (:ok r) "ok" "FAIL")))
      (when-not (:ok r)
        (doseq [line (str/split-lines (pr-str r))]
          (println "  " line))))
    (when (some (fn [[_ r]] (not (:ok r))) reports)
      (System/exit 1))
    nil))
