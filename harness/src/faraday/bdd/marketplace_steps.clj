;; faraday.bdd.marketplace-steps — Gherkin step defs for
;; spec/cells_marketplace_index.feature (nc-2AB2): the marketplace seed index.
;; The steps write the seed index — the exact text racklr-dev/faraday-
;; marketplace ships, rendered by faraday.cells.marketplace — into a temp dir,
;; register it as a hub source in a temp hub home, and assert through the real
;; faraday.cells.hub: browse lists the seed entries, check-update runs clean.
;; The real ~/.faraday/hub is never touched; the install/update round-trip
;; over a real git repo is proved by
;; cells/test/faraday/cells_marketplace_step_test.clj, and the pure seed by
;; harness/test/faraday/cells_marketplace_spec.clj.
(ns faraday.bdd.marketplace-steps
  (:require [clojure.java.io :as io]
            [faraday.cells.hub :as hub]
            [faraday.cells.marketplace :as marketplace]
            [tbd :as g])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- tmpdir
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(def raw-defs
  [[#"^Given the faraday-marketplace seed index$"
    (fn []
      (let [d (tmpdir "faraday-marketplace-seed-")]
        (spit (io/file d "cells.edn") (marketplace/seed-index-text))
        (swap! ctx assoc :index-dir d)
        true))]

   ["^When hub browse runs against the index$"
    (fn []
      (let [home (tmpdir "faraday-marketplace-hub-")]
        (hub/add-source! home (.getAbsolutePath (io/file (:index-dir @ctx) "cells.edn")))
        (swap! ctx assoc :hub home :entries (hub/browse home))
        true))]

   ["^Then the seed entries are listed$"
    (fn []
      (let [entries (:entries @ctx)
            names (mapv :name entries)]
        (assert! (= (marketplace/seed-names) names)
                 (str "browse did not list the seed entries: " (pr-str entries)))
        (assert! (every? (fn [e] (and (:git e) (:commit e))) entries)
                 (str "a seed entry lost its pin: " (pr-str entries)))
        true))]

   ["^Given the seed index registered as a source$"
    (fn []
      (let [home (tmpdir "faraday-marketplace-src-")
            store (tmpdir "faraday-marketplace-store-")]
        (when-not (:index-dir @ctx)
          (let [d (tmpdir "faraday-marketplace-seed-")]
            (spit (io/file d "cells.edn") (marketplace/seed-index-text))
            (swap! ctx assoc :index-dir d)))
        (hub/add-source! home (.getAbsolutePath (io/file (:index-dir @ctx) "cells.edn")))
        (swap! ctx assoc :hub home :store store)
        true))]

   ["^When check-update runs$"
    (fn []
      (let [{:keys [hub store]} @ctx
            r (hub/check-update hub store)]
        (swap! ctx assoc :result r)
        true))]

   ["^Then it completes clean$"
    (fn []
      (let [r (:result @ctx)]
        (assert! (vector? r)
                 (str "check-update did not return a vector: " (pr-str r)))
        (assert! (empty? r)
                 (str "an empty store should report no cells: " (pr-str r)))
        (assert! (not-any? :update? r)
                 (str "check-update flagged an update over an empty store: "
                      (pr-str r)))
        true))]])

(def defs raw-defs)
