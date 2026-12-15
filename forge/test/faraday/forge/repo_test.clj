(ns faraday.forge.repo-test
  "Hermetic tests for the forge plumbing: init, stage/install round trip with
  the base check and header gate, catalog regeneration, move, and the lock.
  Every call takes the throwaway repo dir explicitly; nothing touches the real
  forge repo."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.forge.repo :as repo])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- sh
  [& cmd]
  (apply repo/sh! cmd))

(defn- write-tool
  "A staged tool file with a forge-v1 header; returns its path."
  [dir name purpose]
  (let [f (str dir "/" name)]
    (spit f (str "#!/bin/sh\n# forge-v1: " purpose "\necho " name "\n"))
    f))

(deftest init-creates-and-commits
  (let [d (str (tmp "forge-init"))]
    (repo/ensure-repo! d)
    (is (.exists (io/file d ".git")))
    (is (.exists (io/file d "CATALOG.md")))
    (is (= 0 (:exit (sh "git" "-C" d "rev-parse" "--verify" "HEAD"))))))

(deftest stage-install-round-trip
  (let [d (str (tmp "forge-io"))
        _ (repo/ensure-repo! d)
        staged (write-tool (str (tmp "forge-stage")) "trawl" "trawl logs since a date")
        s (repo/stage d nil "trawl")
        _ (is (= "absent" (:base s)))
        r (repo/install! d staged "trawl" "absent" "add trawl")]
    (is (.exists (io/file d "bin/trawl")))
    (is (.canExecute (io/file d "bin/trawl")))
    (is (re-find #"trawl logs since a date" (slurp (str d "/CATALOG.md"))))
    (is (seq (:commit r)))))

(deftest header-gate-refuses
  (let [d (str (tmp "forge-hdr"))
        _ (repo/ensure-repo! d)
        nohdr (str (tmp "forge-nohdr") "/plain")]
    (spit nohdr "#!/bin/sh\necho hi\n")
    (is (thrown? Exception
                 (repo/install! d nohdr "plain" "absent" "add plain")))
    (try (repo/install! d nohdr "plain" "absent" "add plain")
         (catch Exception e
           (is (= 7 (-> e ex-data :code)))))))

(deftest base-mismatch-refuses
  (let [d (str (tmp "forge-base"))
        _ (repo/ensure-repo! d)
        staged (write-tool (str (tmp "forge-base2")) "x" "an x tool")
        _ (repo/install! d staged "x" "absent" "add x")]
    (try (repo/install! d staged "x" "absent" "again")
         (catch Exception e
           (is (= 3 (-> e ex-data :code)))))))

(deftest move-global-to-project
  (let [d (str (tmp "forge-move"))
        proj (str (tmp "forge-proj"))
        _ (repo/ensure-repo! d)
        _ (.mkdirs (io/file proj))
        _ (sh "git" "-C" proj "init" "-q")
        staged (write-tool (str (tmp "forge-move2")) "m" "a movable tool")
        _ (repo/install! d staged "m" "absent" "add m")]
    (is (seq (:commit (repo/move! d "m" :project proj))))
    (is (.exists (io/file d "projects" (repo/project-key-for proj) "bin/m")))
    (is (not (.exists (io/file d "bin/m"))))))

(deftest lock-times-out
  (let [d (str (tmp "forge-lock"))
        _ (repo/ensure-repo! d)
        lock (str (str/trim (:out (sh "git" "-C" d "rev-parse" "--absolute-git-dir"))) "/forge.lock")
        _ (.mkdirs (io/file lock))
        _ (spit (str lock "/pid") (str/trim (:out (sh "sh" "-c" "echo $$"))))]
    (try (repo/with-lock d 1 (fn [_] :no))
         (catch Exception e
           (is (= 4 (-> e ex-data :code)))))))

(let [{:keys [fail error]} (clojure.test/run-tests)]
  (System/exit (if (zero? (+ fail error)) 0 1)))
