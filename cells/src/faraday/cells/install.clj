(ns faraday.cells.install
  "Land a cell from git at a pinned commit. The checks are nodecode's: the
clone's HEAD equals the pinned commit, no symlinks, no git hooks beyond the
shipped samples, no submodules, deps.edn present, manifest valid. A cell that
fails any check never reaches the store: the half-landed clone is removed."
  {:author "racklr"}
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.registry :as registry])
  (:import [java.nio.file Files]
           [java.time Instant]))

(defn head-sha
  "The full commit a working tree sits on."
  [dir]
  (cells/git! dir "rev-parse" "HEAD"))

(defn verify-commit!
  "Throw unless the working tree sits exactly on commit."
  [dir commit]
  (let [head (head-sha dir)]
    (when-not (= head commit)
      (throw (ex-info "pinned commit mismatch"
                      {:expected commit :got head :dir (str dir)})))
    head))

(defn- walk-files
  "Every entry under dir, recursively; symlinked directories are listed but
never followed, so a symlink cycle cannot hang the walk."
  [dir]
  (loop [queue (into clojure.lang.PersistentQueue/EMPTY [(io/file dir)])
         acc []]
    (if (seq queue)
      (let [f (peek queue)
            q (pop queue)
            kids (when (and (.isDirectory f)
                            (not (Files/isSymbolicLink (.toPath f))))
                   (seq (.listFiles f)))]
        (recur (if kids (apply conj q kids) q) (conj acc f)))
      acc)))

(defn no-symlinks!
  "Throw when any entry under dir is a symlink."
  [dir]
  (doseq [f (walk-files dir)]
    (when (Files/isSymbolicLink (.toPath f))
      (throw (ex-info "cell contains a symlink" {:file (str f)}))))
  true)

(defn no-hooks!
  "Throw when .git/hooks carries anything but the shipped *.sample files."
  [dir]
  (let [hooks (io/file dir ".git" "hooks")]
    (when (.isDirectory hooks)
      (doseq [f (.listFiles hooks)]
        (when-not (registry/hook-ok? (.getName f))
          (throw (ex-info "cell carries a git hook" {:hook (str f)})))))
    true))

(defn no-submodules!
  "Throw when the repo declares or carries submodules."
  [dir]
  (when (.exists (io/file dir ".gitmodules"))
    (throw (ex-info "cell carries submodules" {:dir (str dir)})))
  (let [out (cells/git! dir "submodule" "status")]
    (when (seq (str/trim out))
      (throw (ex-info "cell carries submodules" {:status out}))))
  true)

(defn check-cell!
  "Run every check against a candidate cell dir (the folder whose deps.edn
carries the manifest). Returns the validated manifest."
  [dir]
  (when-not (.exists (io/file dir "deps.edn"))
    (throw (ex-info "cell has no deps.edn" {:dir (str dir)})))
  (let [m (cells/read-manifest dir)]
    (when-not m
      (throw (ex-info "cell manifest missing"
                      {:key cells/manifest-key :dir (str dir)})))
    (cells/validate-manifest! m)
    (no-symlinks! dir)
    m))

(defn install!
  "Clone git at the pinned commit into the store under name, verify HEAD ==
commit, run every check, write the .hub marker. Options:
{:git url :commit full-sha :name cell-name :path? subdir :store-root? dir}.
The clone keeps its .git so updates can fetch. Throws when the cell is already
installed (remove! first); on any failure the half-landed clone is removed."
  [{:keys [git commit name path store-root]
    :or {store-root cells/default-store-root}}]
  (when-let [p (first (registry/install-opts-problems {:git git :commit commit :name name}))]
    (throw (ex-info (str "install! needs " (name (:key (:data p)))) (:data p))))
  (let [root (io/file store-root)
        dir (io/file root name)]
    (.mkdirs root)
    (when (.exists dir)
      (throw (ex-info "cell already installed - remove it first"
                      {:cell (str dir)})))
    (try
      (cells/exec! "git" "clone" "--quiet" git dir)
      (cells/git! dir "checkout" "--quiet" "--detach" commit)
      (verify-commit! dir commit)
      (no-hooks! dir)
      (no-submodules! dir)
      (let [cdir (if path (io/file dir path) dir)]
        (check-cell! cdir)
        (cells/write-marker! dir {:name name
                                  :git git
                                  :commit commit
                                  :path (when path path)
                                  :installed-at (str (Instant/now))})
        {:name name :git git :commit commit :path path
         :manifest (cells/read-manifest cdir)})
      (catch Exception e
        (cells/exec! "rm" "-rf" (str dir))
        (throw e)))))

(defn update!
  "Move an installed git cell to a new commit: fetch, checkout, re-check,
refresh the marker. {:name :commit :store-root?}. Returns the new sha."
  [{:keys [name commit store-root]
    :or {store-root cells/default-store-root}}]
  (let [dir (cells/cell-dir store-root name)
        mk (cells/read-marker dir)]
    (when-not (:git mk)
      (throw (ex-info "update! needs a git-installed cell"
                      {:name name :marker mk})))
    (when (str/blank? (str commit))
      (throw (ex-info "update! needs :commit" {})))
    (cells/git! dir "fetch" "--quiet" "origin")
    (cells/git! dir "checkout" "--quiet" "--detach" commit)
    (verify-commit! dir commit)
    (no-hooks! dir)
    (no-submodules! dir)
    (check-cell! (cells/cell-root dir))
    (cells/write-marker! dir (assoc mk :commit commit
                                     :updated-at (str (Instant/now))))
    commit))

(defn remove!
  "Delete an installed cell from the store."
  ([name] (remove! cells/default-store-root name))
  ([store-root name]
   (let [dir (cells/cell-dir store-root name)]
     (when (.exists dir)
       (cells/exec! "rm" "-rf" (str dir)))
     name)))
