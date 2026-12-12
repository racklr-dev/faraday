(ns faraday.cells-shareable-step-test
  "Hermetic tests for the first shareable cell (nc-ADBB): the taskboard cell,
  extracted from faraday.harness.taskboard, publishes through faraday.cells.
  shareable's repo-files. The entry passes the registry's index gate and pins a
  full sha; deps-text parses back to the manifest (no drift); a fresh store
  installs the cell from an index pinned at a local repo built from repo-files;
  the loader registers the cell's tools and they exec; and the cell travels with
  its own test file, byte-exact. The real ~/.faraday is never touched; the pure
  seam is writ-proven by harness/test/faraday/cells_shareable_spec.clj."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [faraday.cells.loader :as loader]
            [faraday.cells.registry :as registry]
            [faraday.cells.shareable :as sh])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- git!
  "git -C dir <args>, via cells/exec!."
  [dir & args]
  (apply cells/exec! "git" "-C" (str dir) args))

(defn- build-repo!
  "Write shareable/repo-files out into a fresh dir and commit them; the commit
  sha is the pin. Returns the repo dir."
  []
  (let [d (tmp "faraday-shareable-repo-")]
    (doseq [[p t] sh/repo-files]
      (let [f (io/file d p)
            parent (.getParentFile f)]
        (when parent (.mkdirs parent))
        (spit f t)))
    (git! d "init" "-q")
    (git! d "config" "user.email" "cell-test@example.com")
    (git! d "config" "user.name" "cell-test")
    (git! d "add" "-A")
    (git! d "commit" "-q" "-m" "taskboard cell (generated from faraday.cells.shareable)")
    d))

(defn- install-locally!
  "Build the cell's repo from repo-files, pin a temp index at it, and install
  into a fresh store through the real hub. Returns {:repo :sha :store}."
  []
  (let [repo (build-repo!)
        sha (git! repo "rev-parse" "HEAD")
        store (tmp "faraday-shareable-store-")
        home (tmp "faraday-shareable-hub-")
        index (tmp "faraday-shareable-index-")
        entry (assoc sh/entry :git (.getAbsolutePath repo) :commit sha)]
    (spit (io/file index "cells.edn") (pr-str {:format 1 :cells [entry]}))
    (hub/add-source! home (.getAbsolutePath (io/file index "cells.edn")))
    (let [entries (hub/browse home)]
      (hub/install-from-index! (first entries) store))
    {:repo repo :sha sha :store store}))

(deftest entry-passes-the-gate-and-pins-the-published-repo
  (testing "the entry is a valid index entry pinned at a full sha"
    (is (registry/index-valid? {:format 1 :cells [sh/entry]}))
    (is (empty? (registry/index-problems {:format 1 :cells [sh/entry]})))
    (is (true? (sh/entry-valid?)))
    (is (re-matches #"[0-9a-f]{40}" (:commit sh/entry)))
    (is (= "taskboard" (:name sh/entry)))
    (is (= "git@github.com:racklr-dev/faraday-cell-taskboard.git" (:git sh/entry)))))

(deftest deps-text-round-trips-to-the-manifest
  (testing "the shipped deps.edn text parses back to the manifest"
    (is (= sh/manifest (sh/deps-manifest)))
    (is (true? (sh/manifest-valid?)))))

(deftest fresh-store-installs-the-cell-from-the-index
  (testing "a local repo built from repo-files installs through the real hub"
    (let [{:keys [sha store]} (install-locally!)]
      (is (cells/installed? store "taskboard"))
      (let [c (first (cells/list-cells store))]
        (is (= "taskboard" (:name c)))
        (is (= sha (:sha c)))
        (is (true? (:enabled? c)))))))

(deftest the-loader-registers-the-cell-tools
  (testing "boot-load! registers the cell's provides and the tools exec"
    (let [{:keys [store]} (install-locally!)]
      (let [r (loader/boot-load! store (fn [_m] nil))]
        (is (= ["taskboard"] (:loaded r)))
        (is (empty? (:errors r)))
        (is (= (sh/tool-names) (mapv :name (loader/cell-tool-specs))))
        (let [parse (loader/cell-tool "taskboard/parse-task")]
          (is (some? parse))
          (is (= {:sub "add" :positional ["foo"] :flags {:priority "high"}}
                 ((:exec parse) {:line "add foo --priority high"}))))
        (let [board (loader/cell-tool "taskboard/render-board")]
          (is (some? board))
          (is (= ["a" "b"] (mapv :task-id
                             ((:exec board) {:tasks [{:id "b" :title "z" :status "done"}
                                                     {:id "a" :title "y" :status "open"}]})))))
        (let [show (loader/cell-tool "taskboard/show-task")]
          (is (some? show))
          (is (= ["id" "title" "status" "priority"]
                 (mapv :label ((:exec show) {:task {:id "nc-1" :title "t"
                                                    :status "open" :priority "high"}})))))))))

(deftest the-cell-travels-with-its-own-tests
  (testing "the installed store holds the cell's own test file, byte-exact"
    (let [{:keys [store]} (install-locally!)
          f (io/file (cells/cell-root (cells/cell-dir store "taskboard"))
                     "test" "taskboard_test.clj")]
      (is (.isFile f))
      (is (= sh/test-text (slurp f))))))

(let [s (clojure.test/run-tests 'faraday.cells-shareable-step-test)]
  (when-not (zero? (+ (:fail s) (:error s)))
    (System/exit 1)))
