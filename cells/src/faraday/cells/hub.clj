(ns faraday.cells.hub
  "The marketplace. An index is nodecode's hub shape - {:format 1 :cells
[{:name :git :commit :path? :description :license :depends_on? :category?
:min-runtime? :provides?}]} - served from a git repo (cells.edn at its root),
an https URL, or a local path. Indexes are EDN, same shape as nodecode's hub
JSON, which keeps the module dependency-free. Sources live in
~/.faraday/hub/sources.edn; the last good fetch of each is cached beside it so
browse works offline. install-from-index! lands an entry through
faraday.cells.install; check-update compares installed pins against the index
(the nodecode \"Default updated\" seam)."
  {:author "racklr"}
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [faraday.cells.install :as install]
            [faraday.cells.registry :as registry]
            [faraday.cells.surface :as surface]))

(def default-hub-home
  "Where hub sources and caches live: ~/.faraday/hub."
  (str (System/getProperty "user.home") "/.faraday/hub"))

(defn sources-file
  "The sources.edn path under a hub home."
  [hub-home]
  (io/file hub-home "sources.edn"))

(defn cache-file
  "The cache file holding the last good fetch of a source."
  [hub-home src]
  (io/file hub-home "cache" (registry/cache-file-name src)))

(defn read-sources
  "The registered source strings, or []."
  ([] (read-sources default-hub-home))
  ([hub-home]
   (let [f (sources-file hub-home)]
     (when (.isFile f)
       (try (edn/read-string (slurp f))
            (catch Exception _ []))))))

(defn add-source!
  "Register an index source (git repo, https URL, or local path). Idempotent."
  ([src] (add-source! default-hub-home src))
  ([hub-home src]
   (let [srcs (vec (read-sources hub-home))]
     (when-not (some #{src} srcs)
       (.mkdirs (io/file hub-home))
       (spit (sources-file hub-home) (pr-str (conj srcs src))))
     src)))

(defn- validate-index!
  "Throw over the first problem registry/index-problems finds. Returns the
entries."
  [idx]
  (when-let [p (first (registry/index-problems idx))]
    (throw (ex-info (case (:problem p)
                      :not-a-map "hub index needs :format 1"
                      :bad-format "hub index needs :format 1"
                      :bad-cells "hub index needs a :cells vector"
                      :bad-entry "hub entry needs :name :git :commit"
                      "hub index invalid")
                    (:data p))))
  (:cells idx))

(defn- read-index-text
  "Parse index text as EDN and validate it."
  [text src]
  (try (validate-index! (edn/read-string text))
       (catch Exception e
         (throw (ex-info "hub index unreadable (EDN required, nodecode-JSON shape)"
                         {:source src} e)))))

(defn- fetch-source
  "Fetch one source's entries. A source ending .edn/.json is slurped directly
(local path or https URL); anything else is cloned/pulled as a git repo and its
cells.edn (or index.edn) read. Returns the validated entries vector."
  [hub-home src]
  (let [s (str src)]
    (if (or (str/ends-with? s ".edn") (str/ends-with? s ".json"))
      (read-index-text (slurp s) s)
      (let [repo (io/file hub-home "repos" (registry/slug s))]
        (if (.exists (io/file repo ".git"))
          (cells/git! repo "pull" "--quiet" "--ff-only")
          (do (.mkdirs (.getParentFile repo))
              (cells/exec! "git" "clone" "--quiet" s repo)))
        (let [idx (first (keep (fn [n] (let [f (io/file repo n)]
                                         (when (.isFile f) (slurp f))))
                               ["cells.edn" "index.edn"]))]
          (when-not idx
            (throw (ex-info "index repo holds no cells.edn or index.edn"
                            {:source s})))
          (read-index-text idx s))))))

(defn browse
  "Fetch every registered source (falling back to the last good cache when a
fetch fails), merge entries by name (later sources win), sorted by name."
  ([] (browse default-hub-home))
  ([hub-home]
   (->> (read-sources hub-home)
        (map (fn [src]
               (try (fetch-source hub-home src)
                    (catch Exception _
                      (let [c (cache-file hub-home src)]
                        (when (.isFile c)
                          (try (edn/read-string (slurp c))
                               (catch Exception _ nil))))))))
        (remove nil?)
        (apply concat)
        (reduce (fn [acc e] (assoc acc (:name e) e)) {})
        vals
        (sort-by :name)
        vec)))

(defn install-from-index!
  "Land an index entry (or any {:name :git :commit} map) into the store."
  ([entry] (install-from-index! entry default-hub-home))
  ([entry store-root]
   (install/install! {:git (:git entry)
                      :commit (:commit entry)
                      :path (:path entry)
                      :name (:name entry)
                      :store-root store-root})))

(defn check-update
  "Compare installed git cells against the index: [{:name :version :pinned
:available :update?}]. Cells absent from the index report :update? false."
  ([] (check-update default-hub-home))
  ([hub-home] (check-update hub-home cells/default-store-root))
  ([hub-home store-root]
   (let [index (into {} (map (juxt :name identity) (browse hub-home)))]
     (vec (for [c (cells/list-cells store-root)
                :when (some? (:sha c))]
            (let [e (get index (:name c))]
              {:name (:name c)
               :version (:version c)
               :pinned (:sha c)
               :available (:commit e)
               :update? (registry/update-decision (:sha c) (:commit e))}))))))

;; ---- the Default-updated compare flow ---------------------------------------------------
;; The nodecode pattern: the default moved underneath a locally changed cell,
;; and the operator resolves Keep mine (the local text stands, the pin stays)
;; or Take new (the working tree's changes are discarded, the cell moves to
;; the index's commit). The classification is faraday.cells.surface's - total,
;; writ-proven; this side gathers the texts off the real clone and applies the
;; resolution.

(defn- repo-paths
  "Repo-relative tracked paths under a marker's cell root (the whole repo when
the cell carries no :path), path-sorted."
  [dir mk]
  (let [all (->> (cells/git! dir "ls-files")
                 str/split-lines
                 (remove str/blank?)
                 sort)]
    (if-let [p (:path mk)]
      (vec (filter #(str/starts-with? % (str p "/")) all))
      all)))

(defn- show-text
  "The text of a repo-relative path at a commit (git show), nil when the
commit does not carry the path."
  [dir commit path]
  (try (cells/git! dir "show" (str commit ":" path))
       (catch Exception _ nil)))

(defn- working-text
  "The working tree's text for a repo-relative path, nil when the file is
absent (deleted locally). Trimmed like git show's output, so the two sides of
the compare read fair."
  [dir path]
  (let [f (io/file dir path)]
    (when (.isFile f)
      (try (str/trim (slurp f)) (catch Exception _ nil)))))

(defn compare!
  "The Default-updated compare flow for one installed cell: fetch the cell's
remote (degrading when it is unreachable - the available commit may already be
local), gather each tracked file's old default text (at the pin), local text
(the working tree) and new default text (at the index's available commit), and
classify the cell with faraday.cells.surface's comparison-state. Returns
{:name :pinned :available :state :files [{:path :default :local :new}]}. Throws
when the cell is not installed, carries no git pin, or the index holds no entry
for it."
  ([name] (compare! name default-hub-home cells/default-store-root))
  ([name hub-home store-root]
   (let [dir (cells/cell-dir store-root name)
         mk (cells/read-marker dir)
         commit (:commit mk)]
     (when-not (:git mk)
       (throw (ex-info "compare! needs a git-installed cell"
                       {:name name :marker mk})))
     (let [index (into {} (map (juxt :name identity) (browse hub-home)))
           available (:commit (get index name))]
       (when-not available
         (throw (ex-info "compare! needs an index entry for the cell"
                         {:name name})))
       (try (cells/git! dir "fetch" "--quiet" "origin")
            (catch Exception _ nil))
       (let [files (mapv (fn [p] {:path p
                                  :default (show-text dir commit p)
                                  :local (working-text dir p)
                                  :new (show-text dir available p)})
                         (repo-paths dir mk))]
         {:name name
          :pinned commit
          :available available
          :state (surface/comparison-state {:pinned commit
                                            :available available
                                            :files files})
          :files files})))))

(defn resolve-update!
  "Apply one cell's compare resolution. :keep-mine leaves the cell at its pin
with its local text standing; :take-new discards the working tree's tracked-
file changes and moves the cell to the available commit through
faraday.cells.install's update! (re-checked, marker refreshed). An invalid
resolution throws over faraday.cells.surface's resolution-problems. Returns
the decision map {:action :stay|:checkout :commit c}. Untracked files are
never touched - the compare flow judges tracked text only."
  ([name resolution]
   (resolve-update! name resolution default-hub-home cells/default-store-root))
  ([name resolution hub-home store-root]
   (when-let [p (first (surface/resolution-problems resolution))]
     (throw (ex-info "resolve-update! needs :keep-mine or :take-new" (:data p))))
   (let [cmp (compare! name hub-home store-root)
         d (surface/resolve-update {:resolution resolution
                                    :pinned (:pinned cmp)
                                    :available (:available cmp)})]
     (when (= :checkout (:action d))
       (cells/git! (cells/cell-dir store-root name) "checkout" "--" ".")
       (install/update! {:name name
                         :commit (:commit d)
                         :store-root store-root}))
     d)))
