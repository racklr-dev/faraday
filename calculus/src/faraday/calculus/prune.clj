;; faraday.calculus.prune — march M2 prune_tool_output: collapse a tool result
;; over the prune floor into a one-line, tool-specific summary. Pure over
;; (tool, content, opts). The floor is march's 500 chars; a caller may only
;; raise it via :threshold, never lower it, so a learned delta can only prune
;; less aggressively.
(ns faraday.calculus.prune
  (:require [clojure.string :as str]))

(def prune-floor
  "march's prune_pass floor: tool results longer than this many chars fold
  into a one-line summary (a learned delta may only raise it)."
  500)

(defn- tool-string [tool]
  (if (keyword? tool) (name tool) (str (or tool "tool"))))

(defn- normalize-tool [tool]
  (let [t (str/lower-case (tool-string tool))]
    (cond
      (contains? #{"bash" "run_shell" "shell" "exec" "sh"} t) :bash
      (contains? #{"read" "read_file"} t) :read
      (= "grep" t) :grep
      (contains? #{"find" "glob" "list_dir" "list-files" "ls"} t) :find
      :else :default)))

(defn- first-line [s]
  (or (first (remove str/blank? (str/split-lines s))) ""))

(defn- preview [s]
  (let [l (first-line s)]
    (if (> (count l) 80) (subs l 0 80) l)))

(defn prune-tool-output
  "march prune_tool_output: (tool, content) -> content, or a one-line summary
  when (count content) exceeds :threshold. opts: :argv (the command, for
  bash's `cmd`), :threshold (chars; only raises prune-floor)."
  [tool content & {:keys [argv threshold] :or {threshold prune-floor}}]
  (let [content (str (or content ""))
        threshold (max prune-floor (or threshold prune-floor))]
    (if (<= (count content) threshold)
      content
      (let [lines (count (str/split-lines content))
            bytes (count content)]
        (case (normalize-tool tool)
          :bash (str "[bash] `" (str/join " " (or argv [])) "` → " lines " lines")
          :read (str "[read] " bytes " chars, " lines " lines")
          :grep (str "[grep] " lines " matches")
          :find (str "[find] " (first-line content))
          (str (tool-string tool) " " (preview content) "… (" bytes " chars)"))))))
