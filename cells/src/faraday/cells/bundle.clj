(ns faraday.cells.bundle
  "Move a cell without git: export an installed cell to a tarball (no .git, no
build caches), import a tarball into the store under the same checks. The
marker records the tarball's sha256 so a re-import can prove it is the same
bytes. Hashing shells out to sha256sum: jolt provides no MessageDigest
(RFC 0014 :jolt/provides), and the system coreutils are always present."
  {:author "racklr"}
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.install :as install])
  (:import [java.time Instant]))

(defn sha256
  "Hex sha256 of a file's bytes, via sha256sum."
  [f]
  (let [out (cells/exec! "sha256sum" (str f))]
    (first (str/split out #"\s+"))))

(defn export!
  "Tar an installed cell to out (gzip): {:name :out :store-root?}. The cell
folder minus .git/.jolt/.cache. Returns {:name :out :sha256}."
  [{:keys [name out store-root]
    :or {store-root cells/default-store-root}}]
  (let [dir (cells/cell-dir store-root name)]
    (when-not (.exists dir)
      (throw (ex-info "cell not installed" {:name name})))
    (cells/exec! "tar" "czf" out "-C" (str store-root)
                 "--exclude=.git" "--exclude=.jolt" "--exclude=.cache"
                 "--exclude=.off" name)
    {:name name :out out :sha256 (sha256 (io/file out))}))

(defn import!
  "Untar a bundle into the store under name (default: the manifest's :name or
the tarball's single top folder), run every check, write the marker. Throws on
a bad bundle or a name clash."
  [{:keys [tar name store-root]
    :or {store-root cells/default-store-root}}]
  (when-not (and tar (.exists (io/file tar)))
    (throw (ex-info "bundle not found" {:tar tar})))
  (let [stage (io/file (System/getProperty "java.io.tmpdir")
                       (str "faraday-cell-import-" (.toEpochMilli (Instant/now))))]
    (.mkdirs stage)
    (try
      (cells/exec! "tar" "xzf" (str tar) "-C" (str stage))
      (let [tops (vec (filter #(.isDirectory %) (.listFiles stage)))
            root (if (= 1 (count tops))
                   (first tops)
                   (throw (ex-info "bundle must hold exactly one cell folder"
                                   {:tar tar
                                    :tops (map str tops)})))
            m (install/check-cell! root)
            nm (or name (:name m))
            dest (cells/cell-dir store-root nm)]
        (when (.exists dest)
          (throw (ex-info "cell already installed - remove it first"
                          {:cell (str dest)})))
        (.mkdirs (io/file store-root))
        (cells/exec! "mv" (str root) (str dest))
        (cells/write-marker! dest {:name nm
                                   :tarball true
                                   :tarball-sha256 (sha256 (io/file tar))
                                   :source-tar (str tar)
                                   :installed-at (str (Instant/now))})
        {:name nm :manifest m :tarball-sha256 (sha256 (io/file tar))})
      (finally
        (when (.exists stage)
          (cells/exec! "rm" "-rf" (str stage)))))))
