(ns faraday.forge.grow-test
  "Hermetic tests for growing a forged tool into a cell: the pure manifest, the
  full grow (origin pinned, cell landed in the store, marketplace entry
  appended, hub source registered), and the missing-tool refusal. Everything
  takes throwaway dirs; nothing touches the real forge repo or store."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [faraday.forge.grow :as grow]
            [faraday.forge.repo :as repo])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- write-tool
  "A staged tool file with a forge-v1 header; returns its path."
  [dir name purpose]
  (let [f (str dir "/" name)]
    (spit f (str "#!/bin/sh\n# forge-v1: " purpose "\necho " name "\n"))
    f))

(defn- forged
  "A throwaway forge repo with <name> installed; returns the repo dir."
  [name purpose]
  (let [d (str (tmp "forge-grow"))
        staged (write-tool (str (tmp "forge-grow-stage")) name purpose)]
    (repo/ensure-repo! d)
    (repo/install! d staged name "absent" (str "add " name))
    d))

(deftest manifest-shape
  (let [m (grow/cell-manifest "trawl" "trawl logs since a date" :version "1.2.3")]
    (is (= "trawl" (:name m)))
    (is (= "1.2.3" (:version m)))
    (is (= "trawl logs since a date" (:description m)))
    (is (= {:tools ["trawl"]} (:provides m)))
    (is (nil? (:min-runtime m))))
  (let [m (grow/cell-manifest "t" "p" :cell-name "renamed" :min-runtime "0.9")]
    (is (= "renamed" (:name m)))
    (is (= "0.9" (:min-runtime m)))))

(deftest grow-lands-a-cell
  (let [repo (forged "trawl" "trawl logs since a date")
        store (str (tmp "grow-store"))
        cells-root (str (tmp "grow-cells"))
        index (str (tmp "grow-index") "/cells.edn")
        hub-home (str (tmp "grow-hub"))
        r (grow/grow! "trawl" :repo repo :store-root store :cells-root cells-root
                      :index index :hub-home hub-home :version "0.4.0")]
    (is (= "trawl" (:cell r)))
    (is (seq (:commit r)))
    (is (cells/installed? store "trawl"))
    (let [m (cells/read-manifest (cells/cell-dir store "trawl"))]
      (is (= "trawl" (:name m)))
      (is (= "0.4.0" (:version m)))
      (is (= "trawl logs since a date" (:description m))))
    (is (.exists (io/file cells-root "trawl" ".git")))
    (is (:index-entry? r))
    (let [idx (slurp index)]
      (is (re-find #":name \"trawl\"" idx))
      (is (re-find (re-pattern (:commit r)) idx)))
    (is (some #{index} (hub/read-sources hub-home)))))

(deftest grow-refuses-missing-tool
  (let [repo (str (tmp "grow-miss"))
        _ (repo/ensure-repo! repo)]
    (is (thrown? Exception
                 (grow/grow! "nope" :repo repo :store-root (str (tmp "grow-miss-store"))
                             :cells-root (str (tmp "grow-miss-cells")))))))

(let [{:keys [fail error]} (clojure.test/run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
