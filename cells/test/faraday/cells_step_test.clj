(ns faraday.cells-step-test
  "Hermetic tests for the cell loader (nc-50F9): boot-load! over temp stores
  built by hand — an enabled cell's tools register (and exec), a disabled
  cell's stay out, a cell whose code throws at load degrades (log + skip,
  never a crash), an unresolvable tool degrades the same way, and every boot
  resets the registry. The real store is untouched; the pure planning seams
  are writ-proven by harness/test/faraday/cells_loader_spec.clj."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [faraday.cells :as cells]
            [faraday.cells.loader :as loader])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- build-cell!
  "Write one cell into a store by hand: the .hub marker, the deps.edn
  manifest, and the src file. Returns the cell dir."
  [store name manifest provides-src]
  (let [d (cells/cell-dir store name)]
    (.mkdirs (io/file d "src"))
    (cells/write-marker! d {:name name})
    (spit (io/file d "deps.edn")
          (pr-str {:paths ["src"]
                   :faraday/cell (assoc manifest :name name :provides provides-src)}))
    (spit (io/file d "src" "demo.clj")
          "(ns demo)\n(defn hello [] \"hi\")\n")
    d))

(def good-manifest
  {:name "demo-cell" :version "0.1.0" :description "test cell"
   :license "EPL-2.0" :min-runtime "0.8.32"})

(deftest enabled-cells-load-their-tools
  (testing "an installed+enabled cell's tools register into the runtime"
    (let [store (tmp "faraday-loader-on-")]
      (build-cell! store "demo-cell" good-manifest {:tools ["demo/hello"]})
      (let [r (loader/boot-load! store (fn [_m] nil))]
        (is (= ["demo-cell"] (:loaded r)))
        (is (= [] (:errors r)))
        (let [t (loader/cell-tool "demo/hello")]
          (is (some? t))
          (is (= "cell demo-cell provides demo/hello" (:desc t)))
          (is (= "hi" ((:exec t) {}))))
        (is (= [{:name "demo/hello"
                 :desc "cell demo-cell provides demo/hello"
                 :args "{}"
                 :parameters {:type "object" :properties {}}}]
               (loader/cell-tool-specs)))))))

(deftest disabled-cells-stay-out
  (testing "a cell carrying .off never registers, however good its provides"
    (let [store (tmp "faraday-loader-off-")]
      (build-cell! store "demo-cell" good-manifest {:tools ["demo/hello"]})
      (cells/disable! store "demo-cell")
      (let [r (loader/boot-load! store (fn [_m] nil))]
        (is (= [] (:loaded r)))
        (is (= [{:name "demo-cell" :reason :off}] (:skipped r)))
        (is (nil? (loader/cell-tool "demo/hello")))
        (is (= [] (loader/cell-tool-specs)))))))

(deftest failing-cells-degrade
  (testing "a cell whose code throws at load is logged and skipped, boot lives"
    (let [store (tmp "faraday-loader-boom-")
          d (cells/cell-dir store "boom-cell")]
      (.mkdirs (io/file d "src"))
      (cells/write-marker! d {:name "boom-cell"})
      (spit (io/file d "deps.edn")
            (pr-str {:paths ["src"]
                     :faraday/cell (assoc good-manifest :name "boom-cell"
                                          :provides {:tools ["demo/hello"]})}))
      (spit (io/file d "src" "demo.clj")
            "(ns demo)\n(throw (ex-info \"boom\" {}))\n")
      (let [logs (atom [])
            r (loader/boot-load! store #(swap! logs conj %))]
        (is (= [] (:loaded r)))
        (is (= ["boom-cell"] (map :name (:errors r))))
        (is (= 1 (count @logs)))
        (is (re-find #"boom-cell" (first @logs)))
        (is (nil? (loader/cell-tool "demo/hello")))))))

(deftest unresolvable-tools-degrade
  (testing "a cell naming a tool its src does not define degrades like a throw"
    (let [store (tmp "faraday-loader-ghost-")]
      (build-cell! store "ghost-cell" good-manifest {:tools ["demo/missing"]})
      (let [r (loader/boot-load! store (fn [_m] nil))]
        (is (= [] (:loaded r)))
        (is (= ["ghost-cell"] (map :name (:errors r))))
        (is (nil? (loader/cell-tool "demo/missing")))))))

(deftest boot-resets-the-registry
  (testing "every boot starts from an empty registry"
    (let [store (tmp "faraday-loader-reset-")]
      (build-cell! store "demo-cell" good-manifest {:tools ["demo/hello"]})
      (is (= ["demo-cell"] (:loaded (loader/boot-load! store (fn [_m] nil)))))
      (let [empty-store (tmp "faraday-loader-empty-")]
        (is (= [] (:loaded (loader/boot-load! empty-store (fn [_m] nil)))))
        (is (nil? (loader/cell-tool "demo/hello")))
        (is (= [] (loader/cell-tool-specs)))))))

(let [s (clojure.test/run-tests 'faraday.cells-step-test)]
  (when-not (zero? (+ (:fail s) (:error s)))
    (System/exit 1)))
