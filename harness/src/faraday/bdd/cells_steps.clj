;; faraday.bdd.cells-steps — Gherkin step defs for
;; spec/cells_m7b_registry.feature (M7b, nc-98DE): the cell registry's pure
;; seams. The runner runs on the harness classpath, where faraday.cells.registry
;; (the pure seams) sits beside faraday.cells (the impure store side); the steps
;; drive the registry directly - manifest validation over generated manifests,
;; slug and cache naming over generated sources - the same fns
;; faraday.cells validate-manifest!, faraday.cells.hub cache-file/validate-index!
;; and faraday.cells.install lean on. The registry's laws are writ-proven by
;; faraday.cells-registry-spec; the impure side's proofs are
;; cells/test/faraday/cells_test.clj (make test).
(ns faraday.bdd.cells-steps
  (:require [clojure.string :as str]
            [faraday.cells.registry :as reg]
            [tbd :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def raw-defs
  [[#"^Given the cell registry's pure seams$"
    (fn []
      (reset! ctx {:manifests {:well-formed {:name "demo-cell"
                                             :version "0.1.0"
                                             :provides {:tools ["demo-cell/hello"]}}
                               :no-name {:version "0.1.0"}
                               :no-version {:name "demo-cell"}
                               :bad-provides {:name "demo-cell"
                                              :version "0.1.0"
                                              :provides 42}
                               :stray 42}
                   :sources ["https://github.com/racklr-dev/demo-cell"
                             "local/path with spaces"
                             " Racklr_Dev.demo-cell "]})
      true)]

   [#"^When a manifest is validated and a slug is built$"
    (fn []
      (let [{:keys [manifests sources]} @ctx]
        (swap! ctx assoc
               :validations (zipmap (keys manifests)
                                    (map reg/manifest-valid? (vals manifests)))
               :problems (zipmap (keys manifests)
                                 (map reg/manifest-problems (vals manifests)))
               :slugs (mapv reg/slug sources)
               :cache-names (mapv reg/cache-file-name sources)
               :sources sources)
        true))]

   [#"^Then the writ laws hold over generated manifests and slugs$"
    (fn []
      (let [{:keys [validations problems slugs cache-names sources]} @ctx]
        (assert! (true? (:well-formed validations))
                 (str "the well-formed manifest did not validate: " (pr-str problems)))
        (assert! (false? (:no-name validations))
                 (str "a manifest without :name validated: " (pr-str problems)))
        (assert! (= [{:problem :missing-key :data {:key :name}}] (:no-name problems))
                 (str "the :missing-key problem did not carry the key: "
                      (pr-str (:no-name problems))))
        (assert! (false? (:no-version validations))
                 (str "a manifest without :version validated: " (pr-str problems)))
        (assert! (false? (:bad-provides validations))
                 (str "a non-map :provides validated: " (pr-str problems)))
        (assert! (false? (:stray validations))
                 (str "a stray manifest validated: " (pr-str problems)))
        (assert! (every? #(re-find #"^[A-Za-z0-9._-]+$" %) slugs)
                 (str "a slug was not filesystem-safe: " (pr-str slugs)))
        (assert! (= ["https-github.com-racklr-dev-demo-cell"
                     "local-path-with-spaces"
                     "-Racklr_Dev.demo-cell-"]
                    slugs)
                 (str "the slugs did not collapse the unsafe runs: " (pr-str slugs)))
        (assert! (every? #(str/ends-with? % ".edn") cache-names)
                 (str "a cache name lacked its .edn suffix: " (pr-str cache-names)))
        (assert! (= (map (fn [s] (str (reg/slug s) ".edn")) sources) cache-names)
                 (str "a cache name was not its slug plus .edn: " (pr-str cache-names)))
        true))]])

(def defs raw-defs)
