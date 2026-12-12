;; faraday.bdd.shareable-steps — Gherkin step defs for
;; spec/cells_first_shareable.feature (nc-ADBB): the first shareable cell.
;; The steps build the taskboard cell's repo from faraday.cells.shareable's
;; repo-files — the canonical source — into a temp git repo, register a temp
;; index pinned at that commit as a hub source, install into a fresh temp store
;; through the real faraday.cells.hub, and boot the real faraday.cells.loader
;; over it: the cell's tools land in the runtime and in the real catalog. The
;; real ~/.faraday is never touched; the pure seam is writ-proven by
;; faraday.cells-shareable-spec and the tagged deftests are
;; cells/test/faraday/cells_shareable_step_test.clj.
(ns faraday.bdd.shareable-steps
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [faraday.cells.loader :as loader]
            [faraday.cells.shareable :as shareable]
            [faraday.harness.tools :as tools]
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
  "Write shareable/repo-files out into a fresh dir and commit them; the commit
  sha is the pin. Returns the repo dir."
  []
  (let [d (tmpdir "faraday-shareable-repo-")]
    (doseq [[p t] shareable/repo-files]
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

(def raw-defs
  [[#"^Given the extracted cell published at a pinned sha$"
    (fn []
      (let [repo (build-repo!)
            sha (git! repo "rev-parse" "HEAD")
            store (tmpdir "faraday-shareable-store-")
            hub-home (tmpdir "faraday-shareable-hub-")
            index (tmpdir "faraday-shareable-index-")]
        (assert! (re-matches #"[0-9a-f]{40}" sha)
                 (str "the generated repo's pin is not a full sha: " sha))
        (swap! ctx assoc :repo repo :sha sha :store store :hub hub-home :index index)
        true))]

   [#"^When a fresh store installs it from the index$"
    (fn []
      (let [{:keys [repo sha store hub index]} @ctx
            entry (assoc shareable/entry :git (.getAbsolutePath repo) :commit sha)]
        (spit (io/file index "cells.edn")
              (pr-str {:format 1 :cells [entry]}))
        (hub/add-source! hub (.getAbsolutePath (io/file index "cells.edn")))
        (let [entries (hub/browse hub)]
          (assert! (= ["taskboard"] (mapv :name entries))
                   (str "the index did not list the cell: " (pr-str entries)))
          (hub/install-from-index! (first entries) store)
          (assert! (cells/installed? store "taskboard")
                   "the cell did not land in the store")
          (swap! ctx assoc :installed? true)
          true)))]

   [#"^Then the loader registers the cell's tools$"
    (fn []
      (let [{:keys [store]} @ctx
            r (loader/boot-load! store (fn [_m] nil))]
        (assert! (= ["taskboard"] (:loaded r))
                 (str "the cell did not load: " (pr-str r)))
        (assert! (empty? (:errors r))
                 (str "the boot logged a degradation: " (pr-str (:errors r))))
        (assert! (= (shareable/tool-names) (mapv :name (loader/cell-tool-specs)))
                 (str "the catalog did not carry the cell's tools: "
                      (pr-str (loader/cell-tool-specs))))
        (let [parse (loader/cell-tool "taskboard/parse-task")]
          (assert! (some? parse) "taskboard/parse-task did not register")
          (assert! (= {:sub "add" :positional ["foo"] :flags {:priority "high"}}
                      ((:exec parse) {:line "add foo --priority high"}))
                   "taskboard/parse-task did not exec"))
        (let [out (:stdout (tools/list-tools))]
          (assert! (str/includes? out "taskboard/parse-task")
                   "taskboard/parse-task did not appear in list_tools")
          (assert! (str/includes? out "taskboard/render-board")
                   "taskboard/render-board did not appear in list_tools")
          (assert! (str/includes? out "taskboard/show-task")
                   "taskboard/show-task did not appear in list_tools"))
        true))]])

(def defs raw-defs)
