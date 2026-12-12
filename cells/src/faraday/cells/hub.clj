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
            [faraday.cells.registry :as registry]))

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
               :update? (registry/update-decision (:sha c) (:commit e))})))))
)
