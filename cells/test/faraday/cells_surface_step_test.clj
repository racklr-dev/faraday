(ns faraday.cells-surface-step-test
  "Hermetic tests for the console's cells tab (nc-4730, M8): the Default-
updated compare flow over a real git repo. compare! reads the pin and flags
drift; Keep mine stays at the pin with the local text standing; Take new
discards the working tree's changes and re-pins through install/update!; an
invalid resolution is refused; and the install -> enable -> check-update ->
update round-trip runs clean, with the browse rows carrying the whole
surface. The pure seams are writ-proven by
harness/test/faraday/cells_surface_spec.clj. The real ~/.faraday is never
touched."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [faraday.cells.surface :as surface])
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

(defn- build-cell-repo!
  "A hello-like cell repo committed at one commit: deps.edn carrying the
manifest and src/hello.clj. Returns the repo dir."
  []
  (let [repo (tmp "faraday-surface-repo-")]
    (.mkdirs (io/file repo "src"))
    (spit (io/file repo "deps.edn")
          (pr-str {:paths ["src"]
                   :faraday/cell {:name "hello" :version "0.1.0"
                                  :provides {:tools ["hello/greet"]}}}))
    (spit (io/file repo "src" "hello.clj")
          "(ns hello)\n(defn greet [_] \"hi\")\n")
    (git! repo "init" "-q")
    (git! repo "config" "user.email" "cell-test@example.com")
    (git! repo "config" "user.name" "cell-test")
    (git! repo "add" "-A")
    (git! repo "commit" "-q" "-m" "one")
    repo))

(defn- bump!
  "Move the repo: append a line to the src and commit. Returns the new sha."
  [repo]
  (let [f (io/file repo "src" "hello.clj")]
    (spit f (str (slurp f) "(defn bye [_] \"bye\")\n") :append true))
  (git! repo "add" "-A")
  (git! repo "commit" "-q" "-m" "two")
  (git! repo "rev-parse" "HEAD"))

(defn- setup!
  "A temp world: the cell repo at commit one, a temp index registered as a
hub source pinned there, and the cell installed into a temp store. Returns
{:repo :index :home :store :sha1 :entry}."
  []
  (let [repo (build-cell-repo!)
        sha1 (git! repo "rev-parse" "HEAD")
        index (tmp "faraday-surface-index-")
        home (tmp "faraday-surface-hub-")
        store (tmp "faraday-surface-store-")
        entry {:name "hello" :git (str repo) :commit sha1
               :description "the demo"}]
    (spit (io/file index "cells.edn") (pr-str {:format 1 :cells [entry]}))
    (hub/add-source! home (.getAbsolutePath (io/file index "cells.edn")))
    (hub/install-from-index! entry store)
    {:repo repo :index index :home home :store store :sha1 sha1 :entry entry}))

(defn- write-index!
  "Re-pin the index at sha (the entry's git stays the repo)."
  [{:keys [index entry]} sha]
  (spit (io/file index "cells.edn")
        (pr-str {:format 1 :cells [(assoc entry :commit sha)]})))

(deftest compare-flow-reads-the-pins-and-flags-drift
  (testing "up-to-date at the pin, clean once the index moves, drifted on local text"
    (let [w (setup!)]
      ;; index at the pin: nothing to resolve
      (is (= :up-to-date (:state (hub/compare! "hello" (:home w) (:store w)))))
      ;; the repo moves, the index follows: the update is offered, text matches
      (let [sha2 (bump! (:repo w))]
        (write-index! w sha2)
        (let [cmp (hub/compare! "hello" (:home w) (:store w))]
          (is (= :clean (:state cmp)))
          (is (= (:sha1 w) (:pinned cmp)))
          (is (= sha2 (:available cmp))))
        ;; the local text moves under the cell: drifted
        (spit (io/file (:store w) "hello" "src" "hello.clj")
              "(ns hello)\n(defn greet [_] \"mine\")\n")
        (let [cmp (hub/compare! "hello" (:home w) (:store w))]
          (is (= :drifted (:state cmp)))
          (is (some #(and (= "src/hello.clj" (:path %))
                          (str/includes? (or (:default %) "") "greet"))
                    (:files cmp))))))))

(deftest keep-mine-resolves-by-staying-at-the-pin
  (testing "Keep mine: the local text stands, the cell stays at its pin"
    (let [w (setup!)
          sha2 (bump! (:repo w))]
      (write-index! w sha2)
      (let [f (io/file (:store w) "hello" "src" "hello.clj")]
        (spit f "(ns hello)\n(defn greet [_] \"mine\")\n")
        (is (= {:action :stay :commit (:sha1 w)}
               (hub/resolve-update! "hello" :keep-mine (:home w) (:store w))))
        (is (= (:sha1 w) (:sha (first (cells/list-cells (:store w)))))
            "Keep mine moved the pin")
        (is (str/includes? (slurp f) "mine")
            "Keep mine discarded the local text")
        ;; the update is still offered - Keep mine does not take it
        (is (true? (:update? (first (hub/check-update (:home w) (:store w))))))))))

(deftest take-new-resolves-by-checking-out-the-new-default
  (testing "Take new: the local changes are discarded, the cell re-pins"
    (let [w (setup!)
          sha2 (bump! (:repo w))]
      (write-index! w sha2)
      (let [f (io/file (:store w) "hello" "src" "hello.clj")]
        (spit f "(ns hello)\n(defn greet [_] \"mine\")\n")
        (is (= {:action :checkout :commit sha2}
               (hub/resolve-update! "hello" :take-new (:home w) (:store w))))
        (is (= sha2 (:sha (first (cells/list-cells (:store w)))))
            "Take new did not move the pin")
        (is (str/includes? (slurp f) "bye")
            "Take new did not adopt the new default text")
        (is (not (str/includes? (slurp f) "mine"))
            "Take new kept the local text")
        ;; the update is now taken: the flag clears
        (is (false? (:update? (first (hub/check-update (:home w) (:store w))))))))))

(deftest an-invalid-resolution-is-refused
  (testing "a resolution the surface does not know throws, as does a cell not installed"
    (let [w (setup!)]
      (is (thrown? Exception
                   (hub/resolve-update! "hello" :nope (:home w) (:store w)))
          "an invalid resolution was applied")
      (is (thrown? Exception
                   (hub/compare! "absent" (:home w) (:store w)))
          "a cell that is not installed compared anyway"))))

(deftest the-install-enable-check-update-update-round-trip
  (testing "install -> enable -> check-update -> update, the accept's round-trip"
    (let [w (setup!)
          sha2 (bump! (:repo w))]
      ;; installed, enabled by default
      (is (true? (cells/enabled? (:store w) "hello")))
      ;; off, then on again
      (cells/disable! (:store w) "hello")
      (is (false? (cells/enabled? (:store w) "hello")))
      (cells/enable! (:store w) "hello")
      (is (true? (cells/enabled? (:store w) "hello")))
      ;; check-update at the pin: no update
      (is (false? (:update? (first (hub/check-update (:home w) (:store w))))))
      ;; the index moves: check-update flags it, the compare is clean, take-new lands it
      (write-index! w sha2)
      (is (true? (:update? (first (hub/check-update (:home w) (:store w))))))
      (is (= :clean (:state (hub/compare! "hello" (:home w) (:store w)))))
      (hub/resolve-update! "hello" :take-new (:home w) (:store w))
      (is (= sha2 (:sha (first (cells/list-cells (:store w))))))
      (is (false? (:update? (first (hub/check-update (:home w) (:store w))))))
      ;; and the browse rows carry the whole surface
      (let [rows (surface/browse-rows (hub/browse (:home w))
                                      (cells/list-cells (:store w)))]
        (is (= 1 (count rows)))
        (let [r (first rows)]
          (is (true? (:installed? r)))
          (is (true? (:enabled? r)))
          (is (= sha2 (:pinned r)))
          (is (= sha2 (:available r)))
          (is (false? (:update? r))))))))

(let [s (clojure.test/run-tests 'faraday.cells-surface-step-test)]
  (when-not (zero? (+ (:fail s) (:error s)))
    (System/exit 1)))
