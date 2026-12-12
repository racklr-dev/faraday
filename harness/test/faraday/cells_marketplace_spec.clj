;; faraday.cells-marketplace-spec — the writ spec for the marketplace seed
;; (nc-2AB2): the pure data faraday.cells.marketplace ships. seed-index is the
;; index racklr-dev/faraday-marketplace holds, in nodecode's hub shape: format
;; 1, a vector of entries, every entry pinned (:name :git :commit), the index
;; passing faraday.cells.registry's gate. seed-index-text renders the seed
;; exactly as cells.edn holds it and round-trips through EDN; seed-names is
;; the entries' names sorted; seed-valid? is the registry's own verdict.
;; The impure side (faraday.cells.hub's browse/check-update over the seed) is
;; proved by the tagged deftests in
;; cells/test/faraday/cells_marketplace_step_test.clj.
(ns faraday.cells-marketplace-spec
  (:require [clojure.edn :as edn]
            [faraday.cells.marketplace :as mp]
            [faraday.cells.registry :as registry]
            [writ.spec :refer [spec ann law]]))

(spec faraday.cells.marketplace {:require :tested})

(ann seed-index-text [-> Any])
(ann seed-names [-> Any])
(ann seed-valid? [-> Any])

;; ---- the seed index -------------------------------------------------------------------------

;; the seed is a format-1 index
(law seed-is-format-1
  (= 1 (:format mp/seed-index)))

;; the seed's cells is a vector
(law seed-cells-is-a-vector
  (vector? (:cells mp/seed-index)))

;; the seed is not empty - it ships at least one entry
(law seed-is-not-empty
  (pos? (count (:cells mp/seed-index))))

;; the seed passes the registry's gate
(law seed-passes-the-registry-gate
  (registry/index-valid? mp/seed-index))

;; every seed entry carries its pin: name, git, commit
(law every-seed-entry-is-pinned
  (every? (fn [e] (and (:name e) (:git e) (:commit e)))
          (:cells mp/seed-index)))

;; ---- the seed's rendered faces -------------------------------------------------------------

;; the text round-trips through EDN back to the seed
(law text-round-trips
  (= mp/seed-index (edn/read-string (mp/seed-index-text))))

;; the names are the entries' names, sorted
(law names-are-sorted-entry-names
  (= (sort (map :name (:cells mp/seed-index))) (mp/seed-names)))

;; seed-valid? is the registry's verdict on the seed
(law seed-valid-is-true
  (true? (mp/seed-valid?)))
