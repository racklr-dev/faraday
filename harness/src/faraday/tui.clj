;; faraday.tui — pure TUI text helpers. The tool-call line in the transcript
;; shows path arguments shortened to the last three directory components plus
;; the filename, prefixed with an ellipsis when truncated, so a long absolute
;; path does not crowd out the tool name and result metadata on one line. The
;; FULL path is never lost: it lives in the expanded entry; this namespace only
;; shortens the collapsed line.
(ns faraday.tui
  (:require [clojure.string :as str]))

(defn shorten-path
  "Show only the last three directory components plus the filename. A path with
  three or fewer directory components is returned unchanged (no ellipsis).
  Absolute paths keep their leading slash when unchanged; a truncated path is
  prefixed with the ellipsis …/."
  [path]
  (let [p (str path)
        comps (remove str/blank? (str/split p #"/"))]
    (if (<= (count comps) 4)
      p
      (str "…/" (str/join "/" (take-last 4 comps))))))

(defn tool-call-line
  "One collapsed line for a tool call: tool name + shortened path, with any
  result metadata (status, exit code, line count) kept verbatim. Only the path
  is shortened; everything else is preserved."
  [{:keys [tool path status exit lines]}]
  (str (or tool "?")
       (when path (str " " (shorten-path path)))
       (when status (str " · " status))
       (when (some? exit) (str " · exit " exit))
       (when lines (str " · " lines " lines"))))

(def ^:private path-tools
  "Tools whose primary argument is a single file path (so the collapsed line
  shortens it), versus shell tools whose :argv is a command (never shortened)."
  #{"read_file" "write_file" "edit_file" "outline" "grep"})

(defn call-command
  "The display command text for a tool call's collapsed line: the shortened path
  for a file-oriented tool, the joined argv for a shell tool, else nil. Pure —
  a tool call is {:name .. :args {...}}."
  [{:keys [name args]}]
  (cond
    (contains? path-tools name) (some-> (:path args) shorten-path)
    (seq (:argv args)) (str/join " " (map str (:argv args)))
    :else nil))

(defn call-full-path
  "The FULL (unshortened) path for a file-oriented tool call, for the expanded
  view, else nil."
  [{:keys [name args]}]
  (when (contains? path-tools name) (:path args)))
