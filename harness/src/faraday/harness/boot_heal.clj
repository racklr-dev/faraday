;; faraday.harness.boot-heal — self-healing around the sandbox boot
;; environment. Two failure modes bit the chat CLI in the wild: (1) the
;; runner redirects its output to ~/.cache/faraday/boot.log, and Java's
;; ProcessBuilder will NOT create that path's parent directory, so a cleaned
;; cache turned a boot into a bare "Cannot run program setsid … (No such file
;; or directory)" wrapper error; (2) the real cause of a failed boot (e.g. a
;; prlimit EPERM) lived only in that log, invisible in the terminal. This ns
;; holds the pure pieces so the spec can pin the self-heal: recreate the
;; missing dir before boot, and surface the log's tail when the boot fails.
(ns faraday.harness.boot-heal
  (:require [clojure.string :as str]))

(defn boot-log-path
  "Absolute path of the runner's boot log (guest serial console + libkrun)."
  []
  (str (System/getProperty "user.home") "/.cache/faraday/boot.log"))

(defn ensure-boot-log-dir!
  "Self-heal: recreate the boot-log's parent directory if it was removed, so
  the runner can always redirect its output there (Java's ProcessBuilder will
  not create the parent). Returns the boot-log path. The 1-arg arity takes an
  explicit path so the spec can exercise it against a temp dir."
  ([] (ensure-boot-log-dir! (boot-log-path)))
  ([path]
   (.mkdirs (.getParentFile (java.io.File. path)))
   path))

(defn boot-log-tail
  "Last n lines of the boot log, or nil when the file is absent or empty — the
  real cause of a failed boot (e.g. a prlimit EPERM) to surface to the user
  instead of a bare wrapper error."
  [path n]
  (let [f (java.io.File. path)]
    (when (and (.isFile f) (pos? (.length f)))
      (try (str/join "\n" (take-last n (str/split-lines (slurp path))))
           (catch Exception _ nil)))))
