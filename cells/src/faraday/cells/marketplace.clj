(ns faraday.cells.marketplace
  "The marketplace seed. The index racklr-dev/faraday-marketplace ships is
seed-index: {:format 1 :cells [...]} in the nodecode hub shape, EDN at the
repo's root (cells.edn). seed-index-text renders the seed exactly as cells.edn
holds it, so the hermetic steps and the repo never drift. The seed is one
entry: hello, the demo cell that proves the install path end to end. Every
published entry passes faraday.cells.registry/index-problems before it can
land; publishing means adding an entry - see the marketplace README."
  {:author "racklr"}
  (:require [faraday.cells.registry :as registry]
            [faraday.cells.shareable :as shareable]))

(def seed-entry
  "The seed index entry: hello, the demo cell, pinned at its first commit."
  {:name "hello"
   :git "git@github.com:racklr-dev/faraday-cell-hello.git"
   :commit "b742cb52064cb7c00a1471f10e08d68693ad8daa"
   :description "The seed demo cell - greets, to prove a marketplace install end to end."
   :license "EPL-2.0"
   :category "demo"})

(def seed-entries
  "The seed entries, as the index ships them: hello (the demo) and taskboard
  (the first shareable cell, from faraday.cells.shareable)."
  [seed-entry shareable/entry])

(def seed-index
  "The seed index: format 1, the seed entries."
  {:format 1 :cells seed-entries})

(defn seed-index-text
  "The seed index as the text cells.edn holds it."
  []
  (pr-str seed-index))

(defn seed-names
  "The seed entries' names, sorted."
  []
  (sort (map :name seed-entries)))

(defn seed-valid?
  "True when the seed index passes registry/index-valid? - the gate every
published index passes."
  []
  (registry/index-valid? seed-index))
