;; faraday.harness.bootstrap -- the working-context probe + transcript export
;; builders. Pulled out of faraday.harness.chat (Edit 4 chat half,
;; de-composition): the pure functions that turn the surrounding repo (cwd,
;; README, git state, in-progress tasks) into system-prompt lines, plus
;; transcript->markdown and export-session!. No widgets, no board; the git
;; probes take a repo dir and stay nil-safe outside one, and only the git
;; probes run a command -- through the run-cmd seam (defaults to
;; h/run-command). boot-context-lines/in-progress-lines/transcript->markdown
;; are pure so tests pin them without touching the tree.
(ns faraday.harness.bootstrap
  (:require [clojure.string :as str]
            [faraday.harness :as h]
            [faraday.harness.turn :as turn]))

(defn boot-context-lines
  "Compact standing facts about faraday's surroundings, as system-prompt lines.
  Pure; setup-chat probes the facts so tests can pin the rendering."
  [{:keys [cwd proj-root board-ready? project-desc git-summary recent-commits tasks]}]
  (cond-> []
    cwd (conj (if (and proj-root (= proj-root cwd))
                (str "Working directory (project root): " cwd)
                (str "Working directory: " cwd)))
    (and proj-root (not= proj-root cwd)) (conj (str "Project root: " proj-root))
    project-desc  (conj (str "Project: " project-desc))
    (some? board-ready?) (conj (if board-ready?
                                 "Taskboard: ready — board/scope/hook/pool tools work."
                                 "Taskboard: NOT initialized — board/scope/hook tools will error; use run_shell instead (or run `faraday init` first)."))
    git-summary  (conj (str "Git: " git-summary))
    recent-commits (conj (str "Recent commits: " recent-commits))
    (seq tasks)  (conj (str "Open tasks:\n" (str/join "\n" (map #(str "  " %) tasks))))))

(defn top-level-summary
  "First `limit` sorted names in `dir`, joined, for the working context."
  ([dir] (top-level-summary dir 12))
  ([dir limit]
   (try
     (let [f (java.io.File. dir)
           names (sort (seq (.list f)))]
       (when names
         (str (str/join " " (take limit names))
              (when (> (count names) limit) " …"))))
     (catch Exception _ nil))))

(defn readme-desc
  "A one-line project descriptor: the first substantive non-heading line of the
  repo's README, truncated; nil when there is none. Falls back in setup-chat to
  top-level-summary when no README yields a line."
  [dir]
  (try
    (when-let [f (some (fn [n] (let [f (java.io.File. dir n)]
                                 (when (.isFile f) f)))
                       ["README.md" "README" "README.rst" "README.org" "readme.md" "Readme.md"])]
      (let [line (->> (str/split-lines (slurp f))
                      (map str/trim)
                      (remove str/blank?)
                      (remove #(or (str/starts-with? % "#")
                                   (str/starts-with? % "<!--")
                                   (str/starts-with? % "==")
                                   (str/starts-with? % "--")))
                      first)]
        (when line (subs line 0 (min 160 (count line))))))
    (catch Exception _ nil)))

(defn git-branch
  "The current branch of the git repo at `dir`, or nil when not a repo."
  [dir]
  (try
    (let [r (h/run-command ["git" "-C" dir "rev-parse" "--abbrev-ref" "HEAD"] 4000)]
      (when (and (zero? (:exit r)) (seq (str/trim (:out r))))
        (str/trim (:out r))))
    (catch Exception _ nil)))

(defn git-status
  "Short working-tree summary: \"clean\" or \"dirty (N changed[, M staged][, K untracked])\"; nil when not a repo."
  [dir]
  (try
    (let [r (h/run-command ["git" "-C" dir "status" "--porcelain"] 4000)]
      (when (zero? (:exit r))
        (let [lines (remove str/blank? (str/split-lines (:out r)))]
          (if (empty? lines)
            "clean"
            (let [staged (count (filter #(contains? #{\M \A \D \R \C} (first %)) lines))
                  untracked (count (filter #(str/starts-with? % "??") lines))
                  changed (- (count lines) untracked)]
              (str "dirty (" changed " changed"
                   (when (pos? staged) (str ", " staged " staged"))
                   (when (pos? untracked) (str ", " untracked " untracked"))
                   ")"))))))
    (catch Exception _ nil)))

(defn recent-commits
  "Last `n` commit subjects as one line \"abc123 subject | def456 ...\"; nil when not a repo."
  ([dir] (recent-commits dir 4))
  ([dir n]
   (try
     (let [r (h/run-command ["git" "-C" dir "log" (str "-" n) "--format=%h %s"] 4000)]
       (when (zero? (:exit r))
         (let [lines (remove str/blank? (str/split-lines (:out r)))]
           (when (seq lines) (str/join " | " lines)))))
     (catch Exception _ nil))))

(defn git-summary
  "One line \"<branch> · <status>\" (or just the status when detached); nil when not a repo."
  [dir]
  (when-let [status (git-status dir)]
    (let [branch (git-branch dir)]
      (if (and branch (not= branch "HEAD"))
        (str branch " · " status)
        status))))

(defn git-uncommitted-lines
  "The current uncommitted work as system-context lines (git status --short +
  git diff --stat HEAD), so a 'pick up in-progress work' turn continues the
  existing edits instead of re-reading the tree. nil when clean or not a repo.
  `run-cmd` is the command seam for tests."
  ([dir] (git-uncommitted-lines dir #(h/run-command % 4000)))
  ([dir run-cmd]
   (try
     (let [st (run-cmd ["git" "-C" dir "status" "--short"])
           df (run-cmd ["git" "-C" dir "diff" "--stat" "HEAD"])]
       (when (and (zero? (:exit st)) (zero? (:exit df)))
         (let [s (str/trim (str (:out st)))
               d (str/trim (str (:out df)))]
           (not-empty
             (cond-> []
               (seq s) (conj (str "Uncommitted (git status --short):\n" s))
               (seq d) (conj (str "Uncommitted diff (git diff --stat HEAD):\n" d)))))))
     (catch Exception _ nil))))

(defn in-progress-lines
  "System-context lines for every in_progress task, body included, so the model
  starts 'pick up in-progress work' from the task instead of probing task_show.
  Pure over the task maps."
  [tasks]
  (let [clip (fn [s n] (let [s (str s)] (if (> (count s) n) (str (subs s 0 n) "…") s)))]
    (mapv (fn [t]
            (str (:id t) " [" (:priority t) "] " (:title t)
                 (when (seq (str (:body t)))
                   (str "\n  body: " (clip (:body t) 300)))))
          (filter #(= "in_progress" (:status %)) tasks))))

(defn transcript->markdown
  "The conversation as Markdown: each entry becomes a role heading and its
  text. Tool calls are fenced with the argv the model emitted; tool results
  reuse format-tool-result. Pure; tests pin the format."
  [messages]
  (str "# faraday session\n\n"
       (str/join
        "\n\n"
        (map
         (fn [e]
           (case (:role e)
             :user (str "## user\n\n" (or (:content e) (:text e)))
             :assistant (str "## assistant\n\n" (or (:content e) (:text e)))
             :tool-call (let [argv (seq (:argv (:args e)))]
                          (str "## tool-call\n\n```\n"
                               "$" (when (or (:name e) argv) " ")
                               (or (:name e) "")
                               (when argv (str " " (str/join " " (map str argv))))
                               "\n```"))
             :tool-result (str "## tool-result\n\n"
                               (turn/format-tool-result
                                (select-keys e [:name :status :exit :error :text])))
             (str "## " (name (or (:role e) :system)) "\n\n"
                  (or (:content e) (:text e) ""))))
         messages))))

(defn export-session!
  "Write `messages` as Markdown. `path` may be a file path, a directory, or
  blank: blank or a directory writes faraday-<thread-id>.md there (blank -> the
  :cwd opt, default the process cwd). Returns the absolute path written.
  opts: :cwd (default dir), :spit-fn (test seam, default clojure.core/spit)."
  [messages thread-id path & [{:keys [cwd spit-fn]
                               :or {cwd (System/getProperty "user.dir")
                                    spit-fn spit}}]]
  (let [p (cond
            (nil? path) ""
            (str/starts-with? path "~/") (str (System/getProperty "user.home") (subs path 1))
            :else path)
        f (java.io.File. p)
        dir (cond
              (str/blank? p) cwd
              (.isDirectory f) p
              :else nil)
        target (java.io.File. (if dir
                                (str dir java.io.File/separator "faraday-" (or thread-id "session") ".md")
                                p))
        af (.getAbsoluteFile target)
        md (transcript->markdown messages)]
    (spit-fn (.getPath af) md)
    (.getPath af)))
