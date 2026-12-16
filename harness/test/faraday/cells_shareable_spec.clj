;; faraday.cells-shareable-spec — the writ spec for the first shareable cell
;; (nc-ADBB): the pure seam faraday.cells.shareable ships. The taskboard cell's
;; canonical source as data: manifest, the repo's exact file texts, repo-files,
;; and the marketplace entry pinned at the published commit. The laws pin the
;; gates the cell must pass (registry manifest/index), the pin's shape (a full
;; sha at the published repo), the no-drift invariant (deps-text parses back to
;; the manifest; every file text non-blank), and the provides (the tool names
;; are the manifest's, namespaced under the cell). The impure side (the hermetic
;; build -> install -> load path) is proved by the tagged deftests in
;; cells/test/faraday/cells_shareable_step_test.clj.
(ns faraday.cells-shareable-spec
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [faraday.cells.shareable :as sh]
            [writ.spec :refer [spec ann law]]))

(spec faraday.cells.shareable {:require :tested})

(ann tool-names [-> Any])
(ann repo-paths [-> Any])
(ann entry-valid? [-> Any])
(ann manifest-valid? [-> Any])
(ann deps-manifest [-> Any])

;; ---- the gates the cell passes ----------------------------------------------------------

;; the entry passes the registry's index gate
(law entry-passes-the-gate
  (true? (sh/entry-valid?)))

;; the manifest passes the registry's manifest gate
(law manifest-passes-the-gate
  (true? (sh/manifest-valid?)))

;; ---- the pin --------------------------------------------------------------------------------

;; the entry's commit is a full 40-char lowercase sha
(law entry-commit-is-a-full-sha
  (boolean (re-matches #"[0-9a-f]{40}" (:commit sh/entry))))

;; the entry names the cell at the published repo
(law entry-names-the-cell
  (= "taskboard" (:name sh/entry)))

(law entry-git-is-the-published-repo
  (= "git@github.com:racklr-dev/faraday-cell-taskboard.git" (:git sh/entry)))

;; ---- the repo's files ------------------------------------------------------------------------

;; the repo's files are exactly the five published paths
(law repo-files-are-the-published-paths
  (= ["README.md" "deps.edn" "feature/taskboard.feature"
      "src/taskboard.clj" "src/taskboard/flow.clj"
      "test/taskboard_integration_test.clj" "test/taskboard_spec.clj"
      "test/taskboard_test.clj"]
     (sh/repo-paths)))

;; every file's text is a non-blank string
(law every-file-is-non-blank
  (every? (fn [[p t]] (and (string? t) (seq (str/trim t)))) sh/repo-files))

;; the src declares the cell's ns and its three tools
(law src-declares-the-cell
  (and (str/includes? sh/src-text "(ns taskboard")
       (str/includes? sh/src-text "(defn parse-task")
       (str/includes? sh/src-text "(defn render-board")
       (str/includes? sh/src-text "(defn show-task")))

;; the deps text is EDN that parses to a map carrying the manifest
(law deps-text-parses-to-a-map
  (map? (edn/read-string sh/deps-text)))

;; no drift: deps-text parses back to the manifest
(law deps-text-round-trips-to-the-manifest
  (= sh/manifest (sh/deps-manifest)))

;; ---- the cell's test + feature drive the provides -------------------------------------------

;; the cell's own test file drives every provide
(law test-text-drives-every-provide
  (every? (fn [t] (str/includes? sh/test-text t))
          ["tb/parse-task" "tb/render-board" "tb/show-task"]))

;; the cell's feature names every provide
(law feature-text-names-every-provide
  (every? (fn [t] (str/includes? sh/feature-text t))
          ["taskboard/parse-task" "taskboard/render-board" "taskboard/show-task"]))

;; the readme documents the publish path
(law readme-documents-the-publish-path
  (str/includes? sh/readme-text "faraday-marketplace"))

;; ---- the provides ----------------------------------------------------------------------------

;; the tool names are the manifest's provides, in order
(law tool-names-are-the-provides
  (= (vec (get-in sh/manifest [:provides :tools])) (sh/tool-names)))

;; every provided tool is namespaced under the cell
(law tools-are-namespaced-under-the-cell
  (every? (fn [t] (str/starts-with? t "taskboard/")) (sh/tool-names)))
