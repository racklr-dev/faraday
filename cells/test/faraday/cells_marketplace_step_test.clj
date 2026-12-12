(ns faraday.cells-marketplace-step-test
  "Hermetic tests for the marketplace seed (nc-2AB2): the seed index passes
  the registry's gate; hub browse over the seed (written to a temp source,
  never the real repo) lists the seed entries; check-update runs clean over an
  empty store; a full install->check-update->bump->update round-trip over a
  local git repo reports :update? exactly when the index moves; a malformed
  index degrades (dropped, never a crash). The real ~/.faraday/hub is never
  touched; the pure seed is writ-proven by
  harness/test/faraday/cells_marketplace_spec.clj."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [faraday.cells.install :as install]
            [faraday.cells.marketplace :as mp]
            [faraday.cells.registry :as registry])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- seed-source!
  "Write the seed index as a source file; returns its path."
  [dir]
  (let [f (io/file dir "seed-cells.edn")]
    (spit f (mp/seed-index-text))
    (.getAbsolutePath f)))

(defn- git!
  "git -C dir <args>, via cells/exec!."
  [dir & args]
  (apply cells/exec! "git" "-C" (str dir) args))

(deftest seed-index-passes-the-gate
  (testing "the seed is a valid format-1 index with pinned entries"
    (is (registry/index-valid? mp/seed-index))
    (is (empty? (registry/index-problems mp/seed-index)))
    (is (true? (mp/seed-valid?)))
    (is (= (sort (map :name (:cells mp/seed-index))) (mp/seed-names)))))

(deftest browse-lists-the-seed-entries
  (testing "hub browse over the seed source lists the seed entries"
    (let [home (tmp "faraday-mkt-browse-")
          src (seed-source! (tmp "faraday-mkt-src-"))]
      (hub/add-source! home src)
      (let [entries (hub/browse home)]
        (is (= (mapv :name (:cells mp/seed-index)) (mapv :name entries)))
        (is (every? (fn [e] (and (:git e) (:commit e))) entries))))))

(deftest check-update-runs-clean-on-an-empty-store
  (testing "check-update over an empty store reports nothing"
    (let [home (tmp "faraday-mkt-cu-")
          src (seed-source! (tmp "faraday-mkt-cu-src-"))]
      (hub/add-source! home src)
      (is (= [] (hub/check-update home (tmp "faraday-mkt-cu-store-")))))))

(deftest install-and-update-round-trip
  (testing "install pins, check-update flags a moved index, update re-pins"
    (let [repo (tmp "faraday-mkt-repo-")
          store (tmp "faraday-mkt-rt-store-")
          home (tmp "faraday-mkt-rt-hub-")
          index (tmp "faraday-mkt-rt-index-")
          _ (spit (io/file repo "deps.edn")
                  (pr-str {:paths ["src"]
                           :faraday/cell {:name "hello" :version "0.1.0"
                                          :provides {:tools ["hello/greet"]}}}))
          _ (.mkdirs (io/file repo "src"))
          _ (spit (io/file repo "src" "hello.clj")
                  "(ns hello)\n(defn greet [_] \"hi\")\n")
          _ (git! repo "init" "-q")
          _ (git! repo "config" "user.email" "cell-test@example.com")
          _ (git! repo "config" "user.name" "cell-test")
          _ (git! repo "add" "-A")
          _ (git! repo "commit" "-q" "-m" "one")
          sha1 (git! repo "rev-parse" "HEAD")
          entry {:name "hello" :git (str repo) :commit sha1}
          write-index!
          (fn [sha] (spit (io/file index "cells.edn")
                          (pr-str {:format 1 :cells [(assoc entry :commit sha)]})))
          _ (hub/add-source! home (.getAbsolutePath (io/file index "cells.edn")))]
      ;; land the cell through the index
      (hub/install-from-index! entry store)
      (is (cells/installed? store "hello"))
      (is (= sha1 (:sha (first (cells/list-cells store)))))
      ;; index at the pin: no update
      (write-index! sha1)
      (let [r (hub/check-update home store)]
        (is (= 1 (count r)))
        (is (false? (:update? (first r)))))
      ;; the repo moves, the index follows: update flagged
      (spit (io/file repo "NOTE") "moved\n")
      (git! repo "add" "-A")
      (git! repo "commit" "-q" "-m" "two")
      (let [sha2 (git! repo "rev-parse" "HEAD")]
        (write-index! sha2)
        (let [r (hub/check-update home store)]
          (is (true? (:update? (first r)))
              "the moved index did not flag the installed pin"))
        ;; update re-pins, and the flag clears
        (is (= sha2 (install/update! {:name "hello" :commit sha2
                                     :store-root store})))
        (let [r (hub/check-update home store)]
          (is (false? (:update? (first r)))))))))

(deftest malformed-index-is-dropped-not-crashing
  (testing "a source that fails validation degrades, browse never crashes"
    (let [home (tmp "faraday-mkt-bad-")
          d (tmp "faraday-mkt-bad-src-")
          _ (spit (io/file d "cells.edn") "{:format 2 :cells []}")]
      (hub/add-source! home (.getAbsolutePath (io/file d "cells.edn")))
      (is (= [] (hub/browse home))))))

(let [s (clojure.test/run-tests 'faraday.cells-marketplace-step-test)]
  (when-not (zero? (+ (:fail s) (:error s)))
    (System/exit 1)))
