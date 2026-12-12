(ns faraday.cells-test
  "Hermetic tests for the cell registry: manifest reading and validation,
pinned-commit install with its checks, enable/disable, hub index browse and
install-from-index, update detection, and the tarball export/import round
trip. A throwaway git repo and temp stores are the fixtures; the real store is
untouched."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [faraday.cells :as cells]
            [faraday.cells.bundle :as bundle]
            [faraday.cells.hub :as hub]
            [faraday.cells.install :as install])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- run
  [& cmd]
  (apply cells/exec! cmd))

(defn- write-edn!
  "Write a value as EDN (spit's toString is not EDN)."
  [f v]
  (spit f (pr-str v))
  v)

(defn- commit!
  "Commit everything in a fixture repo as the test identity."
  [repo]
  (run "git" "-C" repo "add" "-A")
  (run "git" "-C" repo "-c" "user.email=cell@test" "-c" "user.name=cell"
       "commit" "-q" "-m" "fixture"))

(defn- fixture-repo!
  "A git repo holding one cell (demo-cell) at its root; returns [repo sha]."
  []
  (let [repo (tmp "faraday-cell-src-")]
    (write-edn! (io/file repo "deps.edn")
                {:paths ["src"]
                 :faraday/cell {:name "demo-cell" :version "0.1.0"
                                :description "test cell"
                                :license "EPL-2.0" :min-runtime "0.8.32"
                                :provides {:tools ["demo/hello"]}}})
    (.mkdirs (io/file repo "src"))
    (spit (io/file repo "src" "demo.clj") "(ns demo)\n(defn hello [] \"hi\")\n")
    (run "git" "-C" repo "init" "-q")
    (commit! repo)
    [repo (install/head-sha repo)]))

(deftest manifest-round-trip
  (testing "a manifest reads back through the registry"
    (let [[repo _] (fixture-repo!)
          store (tmp "faraday-cell-store-")]
      (is (not (cells/installed? store "demo-cell")))
      (install/install! {:git (.getAbsolutePath repo)
                         :commit (install/head-sha repo)
                         :name "demo-cell"
                         :store-root store})
      (is (cells/installed? store "demo-cell"))
      (is (cells/enabled? store "demo-cell"))
      (let [cs (cells/list-cells store)]
        (is (= 1 (count cs)))
        (is (= "demo-cell" (:name (first cs))))
        (is (= "0.1.0" (:version (first cs))))
        (is (= ["demo/hello"] (get-in (first cs) [:provides :tools])))))))

(deftest bad-manifest-refused
  (testing "a manifest without :name never lands"
    (let [repo (tmp "faraday-cell-bad-")]
      (write-edn! (io/file repo "deps.edn")
                  {:paths ["src"]
                   :faraday/cell {:version "0.1.0"}})
      (run "git" "-C" repo "init" "-q")
      (commit! repo)
      (let [store (tmp "faraday-cell-store-")]
        (is (thrown? Exception
                     (install/install! {:git (.getAbsolutePath repo)
                                        :commit (install/head-sha repo)
                                        :name "bad-cell"
                                        :store-root store})))
        (is (not (cells/installed? store "bad-cell")))))
    (is (thrown? Exception (cells/validate-manifest! {:version "1"})))))

(deftest pin-mismatch-refused
  (testing "installing at a commit the clone is not on throws"
    (let [[repo _] (fixture-repo!)
          store (tmp "faraday-cell-store-")]
      (is (thrown? Exception
                   (install/install! {:git (.getAbsolutePath repo)
                                      :commit "0000000000000000000000000000000000000000"
                                      :name "demo-cell"
                                      :store-root store}))))))

(deftest symlink-refused
  (testing "a cell carrying a symlink never lands"
    (let [[repo _] (fixture-repo!)]
      (run "ln" "-s" "demo.clj" (str repo "/src/evil.clj"))
      (commit! repo)
      (let [store (tmp "faraday-cell-store-")]
        (is (thrown? Exception
                     (install/install! {:git (.getAbsolutePath repo)
                                        :commit (install/head-sha repo)
                                        :name "demo-cell"
                                        :store-root store})))
        (is (not (cells/installed? store "demo-cell")))))))

(deftest hooks-and-submodules-refused
  (testing "hooks beyond samples and submodules are refused"
    (let [repo (tmp "faraday-hooks-")]
      (.mkdirs (io/file repo ".git" "hooks"))
      (spit (io/file repo ".git" "hooks" "pre-commit") "#!/bin/sh\nexit 0\n")
      (is (thrown? Exception (install/no-hooks! repo)))
      (let [repo2 (tmp "faraday-submods-")]
        (.mkdirs repo2)
        (run "git" "-C" repo2 "init" "-q")
        (spit (io/file repo2 ".gitmodules")
              "[submodule \"x\"]\n path = x\n url = y\n")
        (is (thrown? Exception (install/no-submodules! repo2)))))))

(deftest enable-disable
  (testing "the .off marker toggles without removing"
    (let [[repo _] (fixture-repo!)
          store (tmp "faraday-cell-store-")]
      (install/install! {:git (.getAbsolutePath repo)
                         :commit (install/head-sha repo)
                         :name "demo-cell"
                         :store-root store})
      (cells/disable! store "demo-cell")
      (is (not (cells/enabled? store "demo-cell")))
      (is (cells/installed? store "demo-cell"))
      (cells/enable! store "demo-cell")
      (is (cells/enabled? store "demo-cell")))))

(deftest hub-browse-and-install
  (testing "an index source browses and installs"
    (let [[repo sha] (fixture-repo!)
          hub-home (tmp "faraday-hub-")
          store (tmp "faraday-cell-store-")
          idx (io/file hub-home "index.edn")]
      (.mkdirs hub-home)
      (write-edn! idx {:format 1
                       :cells [{:name "demo-cell"
                                :git (.getAbsolutePath repo)
                                :commit sha
                                :description "test cell"
                                :license "EPL-2.0"}]})
      (hub/add-source! hub-home (.getAbsolutePath idx))
      (let [entries (hub/browse hub-home)]
        (is (= 1 (count entries)))
        (is (= "demo-cell" (:name (first entries)))))
      (hub/install-from-index! (first (hub/browse hub-home)) store)
      (is (cells/installed? store "demo-cell")))))

(deftest check-update-flags-new-pin
  (testing "a newer index commit flags the installed cell"
    (let [[repo sha] (fixture-repo!)
          hub-home (tmp "faraday-hub2-")
          store (tmp "faraday-cell-store-")]
      (install/install! {:git (.getAbsolutePath repo)
                         :commit sha
                         :name "demo-cell"
                         :store-root store})
      (spit (io/file repo "src" "demo.clj")
            "(ns demo)\n(defn hello [] \"hi again\")\n")
      (commit! repo)
      (let [sha2 (install/head-sha repo)
            idx (io/file hub-home "index.edn")]
        (.mkdirs hub-home)
        (write-edn! idx {:format 1
                         :cells [{:name "demo-cell"
                                  :git (.getAbsolutePath repo)
                                  :commit sha2}]})
        (hub/add-source! hub-home (.getAbsolutePath idx))
        (let [updates (hub/check-update hub-home store)]
          (is (= 1 (count updates)))
          (is (true? (:update? (first updates))))
          (is (= sha2 (:available (first updates)))))))))

(deftest bundle-round-trip
  (testing "export then import lands the same cell in a fresh store"
    (let [[repo sha] (fixture-repo!)
          store (tmp "faraday-cell-store-")
          store2 (tmp "faraday-cell-store2-")
          out-dir (tmp "faraday-bundles-")
          tar (io/file out-dir "demo-cell.tgz")]
      (install/install! {:git (.getAbsolutePath repo)
                         :commit sha
                         :name "demo-cell"
                         :store-root store})
      (bundle/export! {:name "demo-cell" :out (str tar) :store-root store})
      (is (.exists tar))
      (let [res (bundle/import! {:tar (str tar) :store-root store2})]
        (is (= "demo-cell" (:name res)))
        (is (cells/enabled? store2 "demo-cell"))
        (is (= "0.1.0" (:version (:manifest res))))
        (is (not (.exists (io/file store2 "demo-cell" ".git"))))))))

(let [{:keys [fail error]} (clojure.test/run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
