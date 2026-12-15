;; faraday.forge.grow — grow a forged tool into an installed cell.
;;
;; The bench and the organism finally talk: a tool that has been forged (staged
;; and installed into the forge repo, carrying its forge-v1: purpose) can be
;; grown into a real faraday cell. grow! builds a :faraday/cell folder from the
;; tool's forge metadata, pins it in a durable git origin under the forge-cells
;; root, and lands it through faraday.cells.install so the whole check pipeline
;; runs (manifest valid, no symlinks/hooks/submodules, .hub marker). Optionally
;; it appends a marketplace index entry and registers that index as a hub
;; source, so the grown cell is browsable and installable like any other. Once
;; it is a pinned installed cell, faraday's evolution loop has something to
;; mutate — the tool has become organic.
(ns faraday.forge.grow
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.hub :as hub]
            [faraday.cells.install :as install]
            [faraday.forge.repo :as repo]
            [faraday.harness.skill :as skill])
  (:import [java.util UUID]))

;; -- paths -------------------------------------------------------------------

(defn default-cells-root
  "Where grown cells keep their durable git origin: $FARADAY_FORGE_CELLS when
  set, else ~/.local/share/faraday/forge-cells."
  []
  (let [env (System/getenv "FARADAY_FORGE_CELLS")]
    (if (and env (not (str/blank? env)))
      env
      (str (System/getProperty "user.home") "/.local/share/faraday/forge-cells"))))

;; -- manifest ------------------------------------------------------------------

(defn cell-manifest
  "The :faraday/cell manifest for a forged tool: name, version, description
  from the forge-v1: purpose, license, optional min-runtime, and :provides
  naming the tool. Pure; cell-name overrides the cell's name."
  [tool-name purpose & {:keys [version license min-runtime cell-name]
                        :or {version "0.1.0" license "EPL-2.0"}}]
  (cond-> {:name (or cell-name tool-name)
           :version version
           :description (or purpose "a forged faraday tool")
           :license license
           :provides {:tools [tool-name]}}
    min-runtime (assoc :min-runtime min-runtime)))

;; -- folder + pin ----------------------------------------------------------------

(defn- write-cell-folder!
  "Materialise a cell folder under dir: deps.edn carrying the manifest and the
  forged tool at bin/<tool-name>, executable. Returns the dir."
  [dir tool-name tool-src manifest]
  (.mkdirs (io/file dir "bin"))
  (spit (str dir "/deps.edn")
        (str "{:paths [\"src\"]\n  :faraday/cell " (pr-str manifest) "}\n"))
  (let [dst (io/file dir "bin" tool-name)]
    (io/copy (io/file tool-src) dst)
    (.setExecutable dst true))
  dir)

(defn- pin-cell!
  "git init the cell folder, commit everything, return the full sha."
  [dir]
  (cells/exec! "git" "-C" dir "init" "-q")
  (cells/exec! "git" "-C" dir "config" "user.name" "faraday-forge")
  (cells/exec! "git" "-C" dir "config" "user.email" "faraday-forge@localhost")
  (cells/exec! "git" "-C" dir "add" "-A")
  (cells/exec! "git" "-C" dir "commit" "-q" "-m" "forge: grow tool into a cell")
  (str/trim (cells/git! dir "rev-parse" "HEAD")))

(defn- build-origin!
  "Rebuild the durable git origin for a cell under <cells-root>/<cell-name> and
  return {:dir :commit}. A previous origin is replaced so re-growing is
  deterministic."
  [cells-root cell-name tool-name tool-src manifest]
  (let [dir (str cells-root "/" cell-name)]
    (cells/exec! "rm" "-rf" dir)
    (.mkdirs (io/file dir))
    (write-cell-folder! dir tool-name tool-src manifest)
    {:dir dir :commit (pin-cell! dir)}))

;; -- marketplace -----------------------------------------------------------------

(defn- read-index
  "The index map at <path>, or a fresh {:format 1 :cells []}."
  [path]
  (let [f (io/file path)]
    (if (.isFile f)
      (try (edn/read-string (slurp f))
           (catch Exception _ {:format 1 :cells []}))
      {:format 1 :cells []})))

(defn publish-entry!
  "Append a marketplace index entry for a landed cell to <index> (a cells.edn
  path), replacing any entry of the same name, and register that path as a hub
  source so browse finds it. Returns the entry."
  [index {:keys [name commit] :as landed} purpose license hub-home]
  (let [entry {:name name :git (:git landed) :commit commit
               :description purpose :license license}
        idx (read-index index)
        cells (vec (remove (fn [e] (= (:name e) name)) (:cells idx)))]
    (.mkdirs (io/file (.getParent (io/file index))))
    (spit index (pr-str (assoc idx :cells (conj cells entry))))
    (hub/add-source! hub-home index)
    entry))

;; -- grow a tools/ bundle ------------------------------------------------------

(defn bundle-skill
  "Load a tools/ bundle .clj and return the defskill map it registered (the new
  entry in the skill registry). load-file runs the bundle's top-level defskill."
  [path]
  (let [before (set (map :name (skill/loaded-skills)))]
    (load-file path)
    (first (remove #(contains? before (:name %)) (skill/loaded-skills)))))

(defn bundle-manifest
  "The :faraday/cell manifest for a tools/ bundle: name, version, description
  from the bundle's :guidance, :provides naming its tools, and :hooks carrying
  the bundle's hooks so they travel with the pinned repo. Pure."
  [{:keys [name guidance tools hooks] :as _skill} & {:keys [version license cell-name]
                                                     :or {version "0.1.0" license "EPL-2.0"}}]
  (cond-> {:name (or cell-name name)
           :version (or version "0.1.0")
           :description (or guidance (str "a forged faraday skill: " name))
           :license (or license "EPL-2.0")
           :provides {:tools (mapv :name tools)}}
    (seq hooks) (assoc :hooks hooks)))

(defn- write-bundle-folder!
  "Materialise a cell folder carrying a tools/ bundle: the bundle at src/<name>.clj
  (so loading the cell registers its tools+hooks through the skill seam) and a
  deps.edn with the bundle manifest. Returns the dir."
  [dir bundle-name bundle-src manifest]
  (.mkdirs (io/file dir "src"))
  (spit (str dir "/deps.edn")
        (str "{:paths [\"src\"]\n  :faraday/cell " (pr-str manifest) "}\n"))
  (io/copy (io/file bundle-src) (io/file dir "src" (str bundle-name ".clj")))
  dir)

;; -- grow! ------------------------------------------------------------------------

(defn grow!
  "Grow the installed forged tool <name> into a cell. Builds a :faraday/cell
  folder from the tool's forge-v1: purpose, pins it in a durable git origin
  under :cells-root, and lands it through faraday.cells.install (full checks,
  .hub marker). Options: :version :license :min-runtime :cell-name :store-root
  :repo :project-root :cells-root :index (a cells.edn path to publish to)
  :hub-home. Returns {:cell :commit :origin :manifest :index-entry?}."
  [name & {:keys [version license min-runtime cell-name store-root repo
                  project-root cells-root index hub-home]
           :or {store-root cells/default-store-root}}]
  (let [repo (or repo (repo/default-repo))
        scope (repo/scope-dir repo project-root)
        tool (str scope "/bin/" name)
        _ (when-not (.exists (io/file tool))
            (throw (ex-info (str "no such forged tool: " tool) {:code 1 :tool name})))
        purpose (repo/header-purpose tool)
        manifest (cell-manifest name purpose :version version :license license
                                :min-runtime min-runtime :cell-name cell-name)
        cell-name (:name manifest)
        cells-root (or cells-root (default-cells-root))
        origin (build-origin! cells-root cell-name name tool manifest)
        landed (install/install! {:git (:dir origin) :commit (:commit origin)
                                  :name cell-name :store-root store-root})
        idx-entry (when index
                    (publish-entry! index (assoc landed :git (:dir origin))
                                    purpose license (or hub-home hub/default-hub-home)))]
    {:cell cell-name
     :commit (:commit origin)
     :origin (:dir origin)
     :manifest manifest
     :index-entry? (boolean idx-entry)}))

(defn grow-bundle!
  "Grow a tools/ bundle <src> (a .clj carrying defskill: tools+hooks+guidance)
  into an installed cell. Loads the bundle to read its skill, builds a manifest
  carrying the tools and hooks, pins it in a durable git origin under :cells-root,
  and lands it through faraday.cells.install. Options as grow!, plus :index and
  :hub-home. Returns {:cell :commit :origin :manifest :hooks :index-entry?}."
  [src & {:keys [version license cell-name store-root cells-root index hub-home]
          :or {store-root cells/default-store-root}}]
  (let [skill (bundle-skill src)
        _ (when-not skill
            (throw (ex-info (str "no defskill registered by " src) {:code 1 :src src})))
        manifest (bundle-manifest skill :version version :license license :cell-name cell-name)
        cell-name (:name manifest)
        cells-root (or cells-root (default-cells-root))
        dir (str cells-root "/" cell-name)
        _ (do (cells/exec! "rm" "-rf" dir) (.mkdirs (io/file dir)))
        _ (write-bundle-folder! dir (:name skill) src manifest)
        commit (pin-cell! dir)
        landed (install/install! {:git dir :commit commit :name cell-name :store-root store-root})
        idx-entry (when index
                    (publish-entry! index (assoc landed :git dir)
                                    (:description manifest) license
                                    (or hub-home hub/default-hub-home)))]
    {:cell cell-name
     :commit commit
     :origin dir
     :manifest manifest
     :hooks (vec (:hooks skill))
     :index-entry? (boolean idx-entry)}))
