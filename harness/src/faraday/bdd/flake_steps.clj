;; faraday.bdd.flake-steps — Gherkin step defs for
;; spec/sandbox_flake_ref.feature: a relative flake ref must point at a flake
;; that exists. The steps build temp folders by hand — one holding a flake.nix,
;; one holding none, one standing in for faraday's own repo — resolve a ref
;; through the real faraday.harness.flake, and assert the ref it hands the
;; sandbox. Nothing here touches the operator's store or the network.
(ns faraday.bdd.flake-steps
  (:require [clojure.java.io :as io]
            [faraday.harness.flake :as flake]
            [tbd :as g])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- tmpdir
  "A fresh temp dir."
  [prefix]
  (.toFile (Files/createTempDirectory prefix (make-array FileAttribute 0))))

(defn- plant-flake!
  "A temp folder that holds a flake.nix, so it is a project as far as nix and
  as far as the walk up from it is concerned."
  [prefix]
  (let [d (tmpdir prefix)]
    (spit (io/file d "flake.nix") "{ outputs = { self }: {} }\n")
    d))

(def raw-defs
  [[#"^Given a project folder holding a flake\.nix$"
    (fn []
      (swap! ctx assoc :cwd (.getAbsolutePath (plant-flake! "flake-project-"))
             :root nil)
      true)]

   [#"^Given a folder holding no flake\.nix$"
    (fn []
      (swap! ctx assoc :cwd (.getAbsolutePath (tmpdir "flake-bare-")) :root nil)
      true)]

   [#"^Given faraday's own repo holding a flake\.nix$"
    (fn []
      (swap! ctx assoc :root (.getAbsolutePath (plant-flake! "flake-repo-")))
      true)]

   [#"^When faraday resolves the ref (.+) from it$"
    (fn [ref]
      (let [{:keys [cwd root]} @ctx
            got (flake/absolute-flake-ref ref cwd root)]
        (swap! ctx assoc :ref ref :got got)
        true))]

   [#"^Then the ref names that folder's flake$"
    (fn []
      (let [{:keys [cwd got]} @ctx]
        (assert! (= (str "path:" cwd "#default") got)
                 (str "the ref did not name the project's own flake: "
                      (pr-str got)))
        true))]

   [#"^Then the ref names faraday's repo flake$"
    (fn []
      (let [{:keys [root got]} @ctx]
        (assert! (= (str "path:" root "#default") got)
                 (str "the ref did not fall back to faraday's repo: "
                      (pr-str got)))
        true))]

   [#"^Then the ref is unchanged$"
    (fn []
      (let [{:keys [ref got]} @ctx]
        (assert! (= ref got)
                 (str "a ref that already says where it lives was rewritten: "
                      (pr-str got)))
        true))]])

(def defs raw-defs)
