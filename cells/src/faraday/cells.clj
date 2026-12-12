(ns faraday.cells
  "The faraday cell registry. A cell is a folder of Clojure - tools, commands,
hooks, routes, settings - that travels as a git repo pinned at a commit or as
a tarball, declaring itself through :faraday/cell in its deps.edn. This
namespace is the store side: where cells live, what they provide, whether
they are enabled. Mirrors nodecode's hub: an index of {:format 1 :cells
[...]}, an install that verifies the pinned commit before a cell lands."
  {:author "racklr"}
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells.registry :as registry])
  (:import [java.io File]))

(def default-store-root
  "Where installed cells live unless a store root is given: ~/.faraday/cells."
  (str (System/getProperty "user.home") "/.faraday/cells"))

(def manifest-key
  "The deps.edn key carrying a cell's manifest."
  :faraday/cell)

(defn exec!
  "Run a command (each element coerced with str), stdout and stderr merged,
throw ex-info on non-zero exit. Returns the trimmed output."
  [& cmd]
  (let [pb (ProcessBuilder. (into-array String (map str cmd)))]
    (.redirectErrorStream pb true)
    (let [p (.start pb)
          out (slurp (.getInputStream p))
          code (.waitFor p)]
      (when (not= code 0)
        (throw (ex-info "command failed" {:cmd cmd :exit code :out out})))
      (str/trim out))))

(defn git!
  "git -C dir <args>, via exec!. Returns the trimmed stdout."
  [dir & args]
  (apply exec! "git" "-C" (str dir) args))

(defn read-deps
  "Read a folder's deps.edn as EDN; nil when absent or unparseable."
  [dir]
  (let [f (io/file dir "deps.edn")]
    (when (.isFile f)
      (try (edn/read-string (slurp f))
           (catch Exception _ nil)))))

(defn read-manifest
  "The :faraday/cell section of a folder's deps.edn, or nil."
  [dir]
  (when-let [deps (read-deps dir)]
    (get deps manifest-key)))

(defn validate-manifest!
  "Throw over the first problem registry/manifest-problems finds. Returns the
manifest when it is well-formed."
  [m]
  (when-let [p (first (registry/manifest-problems m))]
    (throw (ex-info (case (:problem p)
                     :not-a-map "cell manifest must be a map"
                     :missing-key "cell manifest missing key"
                     :provides-not-a-map ":provides must be a map"
                     "cell manifest invalid")
                   (:data p))))
  m)

(defn marker-path
  "The .hub marker file inside a cell folder."
  [dir]
  (io/file dir ".hub"))

(defn read-marker
  "The .hub marker as EDN, or nil. Git installs: {:name :git :commit :path
:installed-at}; bundle installs: {:name :tarball :tarball-sha256
:installed-at}."
  [dir]
  (let [f (marker-path dir)]
    (when (.isFile f)
      (try (edn/read-string (slurp f))
           (catch Exception _ nil)))))

(defn write-marker!
  "Write the .hub marker (EDN) for a cell folder. Returns the marker."
  [dir marker]
  (spit (marker-path dir) (pr-str marker))
  marker)

(defn cell-dir
  "The store folder for a cell name under a store root."
  [store-root name]
  (io/file store-root name))

(defn cell-root
  "The folder whose deps.edn carries the manifest: the cell dir itself, or its
:path subdir when the .hub marker records one (a cell shipped inside a bigger
repo)."
  [dir]
  (let [m (read-marker dir)]
    (if-let [p (:path m)]
      (io/file dir p)
      dir)))

(defn installed?
  "True when a cell sits in the store: the .hub marker is written only
after every check passes."
  ([name] (installed? default-store-root name))
  ([store-root name]
   (boolean (read-marker (cell-dir store-root name)))))

(defn off-marker
  "The .off marker that disables a cell without removing it."
  [store-root name]
  (io/file store-root name ".off"))

(defn enabled?
  "True when installed and not carrying the .off marker."
  ([name] (enabled? default-store-root name))
  ([store-root name]
   (and (installed? store-root name)
        (not (.exists (off-marker store-root name))))))

(defn disable!
  "Mark a cell off: the folder stays, the registry stops loading it."
  ([name] (disable! default-store-root name))
  ([store-root name]
   (spit (off-marker store-root name) "")
   name))

(defn enable!
  "Remove the .off marker."
  ([name] (enable! default-store-root name))
  ([store-root name]
   (let [f (off-marker store-root name)]
     (when (.exists f) (io/delete-file f))
     name)))

(defn list-cells
  "Every installed cell as {:name :version :sha :git :enabled? :description
:provides :path?}, sorted by name."
  ([] (list-cells default-store-root))
  ([store-root]
   (let [root (io/file store-root)]
     (when (.isDirectory root)
       (->> (.listFiles root)
            (filter #(.isDirectory ^File %))
            (keep (fn [d]
                    (let [croot (cell-root d)
                          m (read-manifest croot)
                          mk (read-marker d)]
                      (when m
                        {:name (or (:name m) (.getName d))
                         :version (:version m)
                         :sha (:commit mk)
                         :git (:git mk)
                         :enabled? (not (.exists (off-marker store-root (.getName d))))
                         :description (:description m)
                         :provides (:provides m)
                         :path (:path mk)}))))
            (sort-by :name)
            vec)))))
