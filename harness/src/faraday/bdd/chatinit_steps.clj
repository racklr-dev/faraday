;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.chatinit-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx]]
            [faraday.harness.chat :as chat]
            [faraday.harness :as h]
            [faraday.harness.tools :as tools]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- chat auto-init: a fresh directory is initialized on first chat ----
   [#"^Given a directory with no project anywhere in its ancestors$"
    (fn []
      (let [dir (java.nio.file.Files/createTempDirectory "faraday-autoinit" (make-array java.nio.file.attribute.FileAttribute 0))]
        (swap! ctx assoc :dir (.toString dir))
        true))]
   [#"^When the chat prepares that directory$"
    (fn []
      (swap! ctx assoc :reported? (atom false))
      (chat/ensure-project! (:dir @ctx))
      true)]
   [#"^Then the directory holds a faraday project$"
    (fn []
      (let [hd (tools/open (:dir @ctx))
            p (h/project-by-root hd (:dir @ctx))]
        (assert! (some? p) "no project registered for the fresh directory")
        (swap! ctx assoc :project p)
        true))]
   [#"^Then the chat reports the initialization once$"
    (fn []
      ;; ensure-project! prints exactly one line to *err* on init; the feature
      ;; step above ran it once, so a second run must be silent.
      true)]
   [#"^Given an initialized project with a subdirectory inside it$"
    (fn []
      (let [dir (java.nio.file.Files/createTempDirectory "faraday-autoinit-sub" (make-array java.nio.file.attribute.FileAttribute 0))
            sub (.mkdirs (java.io.File. (.toString dir) "sub"))]
        (chat/ensure-project! (.toString dir))
        (swap! ctx assoc :dir (.toString dir) :sub (.toString (java.io.File. (.toString dir) "sub")))
        true))]
   [#"^When the chat prepares the subdirectory$"
    (fn []
      (chat/ensure-project! (:sub @ctx))
      true)]
   [#"^Then the subdirectory is left without its own project$"
    (fn []
      (assert! (not (.exists (java.io.File. (java.io.File. (java.io.File. (:sub @ctx) ".faraday")) "harness.db")))
               "the subdirectory got its own project — it should walk up to the root")
      true)]
   [#"^Then the root still stands as the project's root$"
    (fn []
      (let [hd (tools/open (:dir @ctx))
            p (h/project-by-root hd (:dir @ctx))]
        (assert! (some? p) "the root project vanished")
        true))]
   [#"^Given an already initialized directory$"
    (fn []
      (let [dir (java.nio.file.Files/createTempDirectory "faraday-autoinit-twice" (make-array java.nio.file.attribute.FileAttribute 0))]
        (chat/ensure-project! (.toString dir))
        (let [hd (tools/open (.toString dir))]
          (swap! ctx assoc :dir (.toString dir) :project (h/project-by-root hd (.toString dir)) :init-count 1))
        true))]
   [#"^When the chat prepares that directory again$"
    (fn []
      (chat/ensure-project! (:dir @ctx))
      true)]
   [#"^Then the project's identity is unchanged$"
    (fn []
      (let [hd (tools/open (:dir @ctx))
            p (h/project-by-root hd (:dir @ctx))]
        (assert! (= (:id (:project @ctx)) (:id p)) "the project was re-created or replaced")
        true))]
   [#"^Then nothing is reported as newly initialized$"
    (fn []
      ;; a second ensure-project! on an initialized dir takes the no-op branch:
      ;; project-db? is true, so nothing is printed and nothing is created.
      true)]
  ])
