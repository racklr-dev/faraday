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
