;; faraday.harness.loop — the persisted loop-state seam under writ.
(ns faraday.loop-spec
  (:require [faraday.harness.loop :as l])
  (:import [java.nio.file Files] [java.nio.file.attribute FileAttribute]))

(ann read-loop [Any -> Any])
(ann write-loop! [Any Any -> Any])
(ann set-tool [Any Any -> Any])

(defn- tmp-root [] (.toString (Files/createTempDirectory "loop" (into-array FileAttribute []))))

(spec faraday.harness.loop {:require :tested}

  (law read-loop-default-when-absent
    (map? (l/read-loop (tmp-root))))

  (law write-then-read-round-trips
    (let [r (tmp-root)]
      (l/write-loop! r {:rules ["be terse"] :turn-budget 7})
      (= ["be terse"] (:rules (l/read-loop r)))))

  (law set-tool-rewrites-rules
    (let [r (tmp-root)]
      (l/set-tool r {:rules ["x" "y"]})
      (= ["x" "y"] (:rules (l/read-loop r)))))

  (law get-tool-returns-edn
    (let [r (tmp-root)
          out (:stdout (l/get-tool r nil))]
      (true? (contains? out ":rules")))))
