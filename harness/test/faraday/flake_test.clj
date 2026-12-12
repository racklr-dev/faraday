;; faraday.flake-test — hermetic tests for faraday.harness.flake: a relative
;; devShell ref resolved from a project folder names that project's flake; from a
;; folder holding none it falls back to faraday's own repo; and a ref that
;; already says where it lives is left alone. Temp folders are built by hand, so
;; the operator's store and the network are untouched. The filesystem-free half
;; is writ-proven by harness/test/faraday/flake_spec.clj.
(ns faraday.flake-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [faraday.harness.flake :as flake])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- tmp
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- project
  "A temp dir holding a flake.nix."
  [prefix]
  (let [d (tmp prefix)]
    (spit (io/file d "flake.nix") "{ outputs = { self }: {} }\n")
    (.getAbsolutePath d)))

(deftest a-relative-ref-from-a-project-names-that-project
  (let [cwd (project "flake-proj-")]
    (is (= (str "path:" cwd "#default")
           (flake/absolute-flake-ref ".#default" cwd nil))
        "a relative ref from a project should name that project's flake")
    (testing "the output of the ref is kept"
      (is (= (str "path:" cwd "#foo")
             (flake/absolute-flake-ref ".#foo" cwd nil))))
    (testing "a bare .# means the default output"
      (is (= (str "path:" cwd)
             (flake/absolute-flake-ref ".#" cwd nil))))))

(deftest a-relative-ref-outside-a-project-falls-back-to-faraday
  (let [cwd (tmp "flake-bare-")
        root (project "flake-repo-")]
    (is (= (str "path:" root "#default")
           (flake/absolute-flake-ref ".#default" (.getAbsolutePath cwd)
                                     root))
        "with no flake.nix above the cwd, the ref should fall back to faraday's repo")
    (testing "and with nowhere to fall back, the ref is left for nix to refuse"
      (is (= ".#default"
             (flake/absolute-flake-ref ".#default" (.getAbsolutePath cwd) nil))))))

(deftest an-absolute-or-remote-ref-is-left-alone
  (let [cwd (tmp "flake-bare-")
        root (project "flake-repo-")]
    (doseq [ref ["path:/srv/proj#default" "/srv/proj#default" "github:o/r#d"
                 "git+https://example.com/o/r.git" ""]]
      (is (= ref (flake/absolute-flake-ref ref (.getAbsolutePath cwd)
                       root))
          (str "the ref " (pr-str ref) " should pass through untouched")))))
