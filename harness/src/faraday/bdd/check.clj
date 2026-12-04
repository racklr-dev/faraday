;; faraday.bdd.check — run everything the .feature files name: writ laws
;; (@covered-by-writ) and clojure.test vars (@covered-by-test). The one command
;; that answers "does every scenario still hold?". Thin -main over
;; jolt.gherkin.check/check!; exits non-zero when any law or test var fails.
;;   Run: make check
(ns faraday.bdd.check
  (:require [clojure.string :as str]
            [jolt.gherkin.check :as check]))

(defn -main [& [dir]]
  (let [{:keys [writ test]} (check/check! (or dir "spec"))
        writ-ok? (every? (fn [[_ r]] (:ok r)) writ)
        test-ok? (every? (fn [[_ s]] (zero? (+ (:fail s 0) (:error s 0)))) test)]
    (doseq [[ns r] writ]
      (println (str "writ " ns " " (if (:ok r) "ok" "FAIL")))
      (when-not (:ok r)
        (doseq [line (str/split-lines (pr-str r))] (println "  " line))))
    (doseq [[v s] test]
      (let [ok? (zero? (+ (:fail s 0) (:error s 0)))]
        (println (str "test " v " " (if ok? "ok" "FAIL")
                     (if ok? "" (str " " (pr-str s)))))))
    (when-not (and writ-ok? test-ok?)
      (System/exit 1))
    nil))
