;; faraday.cells.loader — the cell loader (nc-50F9): at boot the harness reads
;; the store's enabled cells and registers their :provides into the runtime.
;; The IMPURE side: a registry atom of the loaded cells' tools, and boot-load!
;; — reset, plan over the store (faraday.cells.loader-plan's pure seams), load
;; each loading cell's src, resolve its tools' exec, and register. A cell
;; whose code throws at load (or whose tools do not resolve) is logged and
;; skipped, never crashing boot. Mirrors faraday.harness.skill's registry
;; shape: the harness catalog concatenates cell-tool-specs beside its static
;; tools and dispatches cell tools through cell-tool's :exec.
(ns faraday.cells.loader
  {:author "racklr"}
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.cells :as cells]
            [clojure.edn :as edn]
            [faraday.cells.loader-plan :as plan])
  (:import [java.io File]))

;; ---- the registry --------------------------------------------------------------------

(def ^:private registry (atom {}))

(defn clear!
  "Empty the loader registry (boot-load! resets it; tests reset it between
  cases). Returns nil."
  []
  (reset! registry {})
  nil)

(defn cell-tool-specs
  "Every registered cell tool as a tool-spec map (the catalog keys only, no
  :exec), cells in registration order, tools in their cell's :tools order."
  []
  (mapv #(select-keys % [:name :desc :args :parameters])
        (mapcat :tools (vals @registry))))

(defn cell-tool
  "One registered cell tool's full map (:exec included) by tool name, or nil."
  [name]
  (some (fn [t] (when (= name (:name t)) t))
        (mapcat :tools (vals @registry))))

;; ---- the impure boot -----------------------------------------------------------------

(defn- src-files
  "The cell's .clj files under its src dir, path-sorted — load order v1 is
  alphabetical; a cell whose files depend on each other must name them so."
  [croot]
  (let [src (io/file croot "src")]
    (when (.isDirectory src)
      (->> (file-seq src)
           (filter #(.isFile ^File %))
           (filter #(str/ends-with? (.getName %) ".clj"))
           (sort-by #(.getPath ^File %))
           vec))))

(defn- wrap-exec
  "A resolved tool Var as an exec of [args]: a 0-arity tool ignores the args
  map, any other receives it. arglists ride the Var's meta (the fn object
  carries none in jolt), falling back to the fn's meta."
  [v]
  (let [als (or (:arglists (meta v)) (:arglists (meta @v)))
        arity (if (seq als) (count (first als)) 1)]
    (if (zero? arity)
      (fn [_args] (@v))
      (fn [args] (@v args)))))

(defn- manifest-hooks
  "A cell's :hooks from its deps.edn :faraday/cell manifest, or []. Pure read;\n  a missing/unreadable manifest yields [] so boot never trips over hooks."
  [store-root name]
  (try (let [d (cells/cell-dir store-root name)
             m (-> (io/file d "deps.edn") slurp edn/read-string :faraday/cell)]
         (vec (:hooks m)))
       (catch Exception _ [])))

(defn- register-cell!
  "Load one planned cell: load its src files, resolve every tool's exec, and
  store the cell in the registry. Returns the cell name. Throws when the
  cell's code throws at load or a tool does not resolve — boot-load! degrades
  over the throw, so a bad cell never reaches the catalog. resolve hands back
  a Var — ifn? but not fn? — so the tool check is (var? v) plus a callable
  deref."
  [store-root {:keys [name tools]}]
  (let [d (cells/cell-dir store-root name)
        croot (cells/cell-root d)]
    (doseq [f (src-files croot)]
      (load-file (.getPath f)))
    (let [resolved (mapv (fn [t]
                           (let [v (resolve (symbol t))]
                             (when-not (and (var? v) (ifn? @v))
                               (throw (ex-info (str "cell tool " t " did not resolve")
                                               {:tool t})))
                             (assoc (plan/tool-spec-for name t) :exec (wrap-exec v))))
                         tools)]
      (swap! registry assoc name {:cell name :tools resolved :hooks (manifest-hooks store-root name)})
      name)))

(defn cell-hooks
  "Every registered cell's :hooks (from their manifests), flattened. The boot
  seam registers these into the hook store harness-side (the loader can't reach
  it — cells doesn't depend on harness)."
  []
  (mapcat :hooks (vals @registry)))

(defn boot-load!
  "The boot seam: reset the registry, plan over the store's cells, and
  register every loading cell's tools. A cell whose code throws at load (or
  whose tools do not resolve) is logged and skipped — boot never crashes over
  a cell. log receives one line per degradation (default println). Returns
  {:loaded [cell-names] :skipped [{:name :reason}] :errors [{:name :message}]}:
  loaded/skipped carry the plan's decisions, errors the logged degradations."
  ([] (boot-load! cells/default-store-root println))
  ([store-root] (boot-load! store-root println))
  ([store-root log]
   (clear!)
   (let [plan-decisions (plan/cell-plan (mapv #(select-keys % [:name :enabled? :provides])
                                              (cells/list-cells store-root)))]
     (loop [loads (:load plan-decisions) loaded [] errors []]
       (if-let [e (first loads)]
         (let [r (try {:loaded (register-cell! store-root e)}
                      (catch Exception ex
                        (let [m (str "cell loader: skipping " (:name e)
                                     " — " (ex-message ex))]
                          (log m)
                          {:error (:name e) :message m})))]
           (recur (rest loads)
                  (if-let [n (:loaded r)] (conj loaded n) loaded)
                  (if-let [n (:error r)] (conj errors {:name n :message (:message r)})
                    errors)))
         {:loaded loaded :skipped (:skip plan-decisions) :errors errors})))))
