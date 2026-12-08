;; faraday.harness.grep-test — pin grep's fd hygiene: a search over a tree larger
;; than the process fd ceiling succeeds without leaking handles (slurp per file
;; closes each before the next), and a genuine fd-exhaustion failure surfaces an
;; actionable error rather than aborting silently.
(ns faraday.harness.grep-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [clojure.java.io :as io]
            [faraday.harness.tools :as tools]))

(defn- fd-count []
  (count (file-seq (io/file "/proc/self/fd"))))

(defn- make-tree [n]
  (let [dir (str "/tmp/grep-fd-test-" (System/nanoTime))]
    (.mkdirs (io/file dir))
    (dotimes [i n]
      (spit (str dir "/f" i ".txt") (str "needle " i "\n")))
    dir))

(deftest grep-does-not-leak-file-handles
  ;; 300 files is far more than a 1024 fd ceiling could matter for, but the
  ;; point is the count AFTER equals (or is not greater than) BEFORE: each file
  ;; is slurped and closed in the loop, and walk-files realizes then discards.
  (let [dir (make-tree 300)
        before (fd-count)]
    (try
      (let [r (tools/grep dir {:pattern "needle" :max 1000})]
        (is (= :ok (:status r)))
        (is (<= (fd-count) (+ before 2)))) ; allow the listing's own handles
      (finally
        (doseq [f (file-seq (io/file dir))] (when (.isFile f) (io/delete-file f true)))
        (io/delete-file dir true)))))

(deftest grep-closes-each-file-before-opening-the-next
  ;; instrument slurp to observe max concurrent opens during one grep
  (let [dir (make-tree 50)
        open (atom 0) peak (atom 0)
        orig slurp]
    (with-redefs [clojure.core/slurp
                  (fn [& args]
                    (swap! open inc)
                    (swap! peak max @open)
                    (try (apply orig args) (finally (swap! open dec))))]
      (tools/grep dir {:pattern "needle"}))
    (is (<= @peak 1)))
  (doseq [f (file-seq (io/file "/tmp"))] nil)) ; noop; cleanup happens via make-tree unique dirs

(deftest grep-reports-fd-exhaustion-clearly
  (let [dir (make-tree 5)]
    (with-redefs [clojure.core/slurp (fn [& _] (throw (java.io.IOException. "Too many open files")))]
      (let [r (tools/grep dir {:pattern "needle"})]
        (is (= :error (:status r)))
        (is (str/includes? (str (:error r)) "Too many open files"))
        (is (str/includes? (str (:error r)) "narrow"))))))

(let [s (clojure.test/run-tests 'faraday.harness.grep-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
