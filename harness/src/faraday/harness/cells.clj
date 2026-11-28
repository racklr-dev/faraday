;; faraday.harness.cells — nodecode-style standing context cells.
;; The chat injects each cell's note line into every system prompt (they ride
;; every request and survive restarts), the agent expands a full body with
;; cell_show, and adds/drops/keeps them through the tools.
;;
;; Storage is faraday.memory under the reserved "harness" thread-id: each cell
;; is a salient fact keyed cell-<seq> with value {:seq :note :body}, ordered by
;; :seq. A one-time migration folds any legacy .faraday/cells.edn into that
;; thread and renames the file to .faraday/cells.edn.imported.
(ns faraday.harness.cells
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [faraday.memory :as memory]))

(def harness-thread-id
  "The reserved thread-id under which standing context cells live."
  "harness")

(defn cells-file
  "The legacy EDN cell store path (pre-fold), kept for migration."
  [root]
  (str root "/.faraday/cells.edn"))

(defn- cell-key->seq
  "The cell seq a fact-key encodes, or nil when the key is not a cell key."
  [k]
  (let [m (re-matches #"cell-(\d+)" (name k))]
    (when m (Long/parseLong (nth m 1)))))

(defn- cell-key
  "The fact-key for a cell seq."
  [seq]
  (keyword (str "cell-" (long seq))))

(defn read-cells
  "The ordered vector of cell maps {:seq :note :body} for the harness thread,
  sorted by seq. Empty when the memory handle is nil or no cells are stored."
  [mem]
  (if-not mem
    []
    (->> (memory/salient mem harness-thread-id)
         (keep (fn [[k v]]
                 (when (and (cell-key->seq k) (map? v) (number? (:seq v)))
                   {:seq (long (:seq v))
                    :note (str/trim (str (:note v)))
                    :body (str (:body v))})))
         (sort-by :seq)
         vec)))

(defn add-cell!
  "Append a cell with `note` (one-line standing summary) and `body` (full text).
  Returns the added cell map."
  [mem note body]
  (let [cells (read-cells mem)
        seq (inc (reduce max 0 (map :seq cells)))
        c {:seq seq :note (str/trim (str note)) :body (str body)}]
    (memory/note! mem harness-thread-id (cell-key seq) c)
    c))

(defn drop-cells!
  "Drop the cells whose seq is in `ids` (a collection of ints). Returns the new
  cells vector."
  [mem ids]
  (let [ids (set (map long ids))]
    (doseq [c (read-cells mem)]
      (when (contains? ids (:seq c))
        (memory/delete-fact! mem harness-thread-id (cell-key (:seq c)))))
    (read-cells mem)))

(defn keep-cells!
  "Keep only the cells whose seq is in `ids`. Returns the new cells vector."
  [mem ids]
  (let [ids (set (map long ids))]
    (doseq [c (read-cells mem)]
      (when-not (contains? ids (:seq c))
        (memory/delete-fact! mem harness-thread-id (cell-key (:seq c)))))
    (read-cells mem)))

(defn migrate!
  "One-time migration: import a legacy .faraday/cells.edn into the harness
  memory thread and rename it to .faraday/cells.edn.imported. Skips when the
  file is absent, the memory handle is nil, or the harness thread already holds
  facts. Returns the number of cells imported (0 when nothing to do)."
  [root mem]
  (if-not mem
    0
    (let [f (io/file (cells-file root))]
      (if (and (.isFile f)
               (empty? (memory/salient mem harness-thread-id)))
        (let [legacy (try (edn/read-string (slurp f :encoding "UTF-8"))
                          (catch Exception _ []))
              legacy (if (vector? legacy) legacy [])]
          (doseq [[i {:keys [seq note body]}] (map-indexed vector legacy)]
            (let [s (if (number? seq) (long seq) (inc i))]
              (memory/note! mem harness-thread-id (cell-key s)
                            {:seq s :note (str/trim (str note)) :body (str body)})))
          (.renameTo f (io/file (str (.getPath f) ".imported")))
          (count legacy))
        0))))

(defn cells-lines
  "The standing note lines injected into the system prompt: one \"[seq] note\" per
  cell. Pure over the cells vector."
  [cells]
  (mapv (fn [c] (str "[" (:seq c) "] " (:note c))) cells))

(defn show-cell
  "The full body of the cell with seq `id`, or nil when absent."
  [cells id]
  (some (fn [c] (when (= (long id) (:seq c)) (:body c))) cells))

;; -- tool result shapes (same contract as tools/read-file etc.) --------------
(defn- ok [s] {:status :ok :exit 0 :stdout (str s) :stderr ""})
(defn- err [s] {:status :error :exit 1 :stdout "" :stderr (str s) :error (str s)})

(defn list-tool
  "cells: list the standing context cells as note lines."
  [mem _]
  (let [cells (read-cells mem)]
    (ok (if (seq cells)
          (str/join "\n" (cells-lines cells))
          "no cells yet — add one with cell_add (a one-line note + the full text)"))))

(defn add-tool
  "cell_add: append a standing context cell. Returns its seq."
  [mem args]
  (let [note (str (:note args))
        body (str (:body args))]
    (if (str/blank? note)
      (err "cell_add needs a non-empty :note")
      (let [c (add-cell! mem note body)]
        (ok (str "added cell " (:seq c) ": " note))))))

(defn show-tool
  "cell_show: the full body of one cell by seq."
  [mem args]
  (if-let [b (show-cell (read-cells mem) (long (:id args)))]
    (ok b)
    (err (str "cell_show: no cell " (:id args)))))

(defn drop-tool
  "cell_drop: drop the cells whose seqs are in :ids."
  [mem args]
  (let [cells (drop-cells! mem (:ids args))]
    (ok (str "dropped; " (count cells) " cell(s) remain"))))

(defn keep-tool
  "cell_keep: keep only the cells whose seqs are in :ids."
  [mem args]
  (let [cells (keep-cells! mem (:ids args))]
    (ok (str "kept " (count cells) " cell(s)"))))
