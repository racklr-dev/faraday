;; faraday.bdd.check — run everything the .feature files name: triangulation
;; (every @covered-by-test/@covered-by-writ tag must resolve, and no orphan
;; test var may be untagged), then writ laws (@covered-by-writ) and clojure.test
;; vars (@covered-by-test). Thin -main over jolt.gherkin.check/check!; exits 3
;; on triangulation failure, 1 on a law/test failure.
;;   Run: make check
(ns faraday.bdd.check
  (:require [clojure.string :as str]
            [jolt.gherkin.check :as check]))

(defn -main [& [dir]]
  (let [r (check/check! (or dir "spec"))
        missing (:missing r) orphans (:orphans r)
        writ (:writ r) test (:test r)
        tri-ok? (and (empty? missing) (empty? orphans))
        writ-ok? (every? (fn [[_ rep]] (:ok rep)) writ)
        test-ok? (every? (fn [[_ s]] (zero? (+ (:fail s 0) (:error s 0)))) test)]
    (when (or (seq missing) (seq orphans))
      (doseq [{:keys [file line kind target]} missing]
        (println (str "missing " kind " " target " (" file ":" line ")")))
      (doseq [v orphans]
        (println (str "orphan test var " v " (no @covered-by-test tag)")))
      (System/exit 3))
    (doseq [[ns rep] writ]
      (println (str "writ " ns " " (if (:ok rep) "ok" "FAIL")))
      (when-not (:ok rep)
        (doseq [line (str/split-lines (pr-str rep))] (println "  " line))))
    (doseq [[v s] test]
      (let [ok? (zero? (+ (:fail s 0) (:error s 0)))]
        (println (str "test " v " " (if ok? "ok" "FAIL")
                     (if ok? "" (str " " (pr-str s)))))))
    (println (str "check: " (if (and tri-ok? writ-ok? test-ok?) "OK" "FAIL")))
    (when-not (and writ-ok? test-ok?)
      (System/exit 1))
    nil))
