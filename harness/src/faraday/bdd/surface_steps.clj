;; faraday.bdd.surface-steps — Gherkin step defs for
;; spec/cells_m8_marketplace_surface.feature (nc-4730, M8): the console's
;; cells tab. The steps build a temp world — a real git cell repo, an index
;; pinned at its commit, a temp hub home and store — and drive the same seams
;; the console's cells endpoints drive: faraday.cells.hub's
;; install-from-index!/check-update/compare!/resolve-update! over
;; faraday.cells.surface's pure classification. The real ~/.faraday is never
;; touched; the pure seam is writ-proven by
;; harness/test/faraday/cells_surface_spec.clj and the tagged deftests are
;; cells/test/faraday/cells_surface_step_test.clj.
(ns faraday.bdd.surface-steps
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [tbd :as g])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- tmpdir
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- git!
  "git -C dir <args>, via cells/exec!."
  [dir & args]
  (apply cells/exec! "git" "-C" (str dir) args))

(defn- build-repo!
  "A hello-like cell repo committed at one commit: deps.edn carrying the
manifest and src/hello.clj. Returns the repo dir."
  []
  (let [d (tmpdir "faraday-surface-bdd-repo-")]
    (.mkdirs (io/file d "src"))
    (spit (io/file d "deps.edn")
          (pr-str {:paths ["src"]
                   :faraday/cell {:name "hello" :version "0.1.0"
                                  :provides {:tools ["hello/greet"]}}}))
    (spit (io/file d "src" "hello.clj")
          "(ns hello)\n(defn greet [_] \"hi\")\n")
    (git! d "init" "-q")
    (git! d "config" "user.email" "cell-test@example.com")
    (git! d "config" "user.name" "cell-test")
    (git! d "add" "-A")
    (git! d "commit" "-q" "-m" "one")
    d))

(def raw-defs
  [;; ---- the cells tab: a temp marketplace world -------------------------------
   [#"^Given the cells tab in the console$"
    (fn []
      (let [repo (build-repo!)
            sha1 (git! repo "rev-parse" "HEAD")
            index (tmpdir "faraday-surface-bdd-index-")
            home (tmpdir "faraday-surface-bdd-hub-")
            store (tmpdir "faraday-surface-bdd-store-")
            entry {:name "hello" :git (str repo) :commit sha1
                   :description "the demo"}]
        (spit (io/file index "cells.edn") (pr-str {:format 1 :cells [entry]}))
        (hub/add-source! home (.getAbsolutePath (io/file index "cells.edn")))
        (swap! ctx assoc :repo repo :index index :home home :store store
               :sha1 sha1 :entry entry)
        true))]

   ;; ---- the round-trip: installed, enabled, checked, the index moved ----------
   ["^When a cell is installed enabled checked and updated$"
    (fn []
      (let [{:keys [repo index home store entry]} @ctx
            write-index! (fn [sha] (spit (io/file index "cells.edn")
                                         (pr-str {:format 1
                                                  :cells [(assoc entry :commit sha)]})))]
        ;; installed at the pin, enabled, check-update finds nothing
        (hub/install-from-index! entry store)
        (cells/enable! store "hello")
        (assert! (true? (cells/enabled? store "hello"))
                 "the cell did not come up enabled")
        (assert! (false? (:update? (first (hub/check-update home store))))
                 "check-update flagged an update at the pin")
        ;; the repo moves, the index follows: check-update flags the update
        (let [f (io/file repo "src" "hello.clj")]
          (spit f (str (slurp f) "(defn bye [_] \"bye\")\n") :append true))
        (git! repo "add" "-A")
        (git! repo "commit" "-q" "-m" "two")
        (let [sha2 (git! repo "rev-parse" "HEAD")]
          (write-index! sha2)
          (assert! (true? (:update? (first (hub/check-update home store))))
                   "the moved index did not flag the installed pin")
          (swap! ctx assoc :sha2 sha2))
        true))]

   ;; ---- the Default-updated compare flow resolves both ways ---------------------
   ["^Then the Default-updated compare flow resolves Keep mine or Take new$"
    (fn []
      (let [{:keys [home store sha1 sha2]} @ctx
            f (io/file store "hello" "src" "hello.clj")]
        ;; the compare reads clean over the fresh pin's matching text
        (assert! (= :clean (:state (hub/compare! "hello" home store)))
                 "the compare did not read clean")
        ;; Keep mine: the local text stands, the pin stays
        (spit f "(ns hello)\n(defn greet [_] \"mine\")\n")
        (assert! (= {:action :stay :commit sha1}
                    (hub/resolve-update! "hello" :keep-mine home store))
                 "Keep mine did not stay at the pin")
        (assert! (str/includes? (slurp f) "mine")
                 "Keep mine discarded the local text")
        ;; the local text now drifts: the compare reads drifted
        (assert! (= :drifted (:state (hub/compare! "hello" home store)))
                 "the drifted local text did not read drifted")
        ;; Take new: the local changes are discarded, the cell re-pins
        (assert! (= {:action :checkout :commit sha2}
                    (hub/resolve-update! "hello" :take-new home store))
                 "Take new did not check out the available commit")
        (assert! (= sha2 (:sha (first (cells/list-cells store))))
                 "Take new did not move the pin")
        (assert! (str/includes? (slurp f) "bye")
                 "Take new did not adopt the new default text")
        (assert! (false? (:update? (first (hub/check-update home store))))
                 "the taken update still flags")
        true))]])

(def defs raw-defs)
