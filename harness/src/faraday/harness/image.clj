;; faraday.harness.image — jolt.image wired into faraday, three tiers:
;;   Tier 1  post-mortem: a turn fault dumps a crash image (value dump) so the
;;           operator can open the *live* agent state in a jolt REPL.
;;   Tier 2  snapshot/restore: the live session (transcript + derived state)
;;           rides in a single portable .jimg file across machines/arches.
;;   Tier 3  world migration: dump-world!/restore-world! turn a whole live
;;           faraday process into a portable artifact (save-lisp-and-die,
;;           scoped to state).
;;
;; jolt.image writes state, not execution: values with cycles, shared structure,
;; records and metadata travel; open resources (ports, threads) stub out and
;; resolve back via hooks/resolvers. See jolt.image and RFC 0009.
(ns faraday.harness.image
  (:require [jolt.image :as image]
            [clojure.string :as str]))

;; -- secrets -----------------------------------------------------------------

(defn redact-cfg
  "Drop secrets from a resolved config map before it rides in an image that may
  leave the machine. Recurses into nested maps."
  [cfg]
  (if (map? cfg)
    (reduce-kv (fn [acc k v]
                 (assoc acc k (if (#{:api-key :api_key :authorization :token} k)
                                (if (seq (str v)) "<set>" "<unset>")
                                (redact-cfg v))))
               {} cfg)
    cfg))

;; -- paths -------------------------------------------------------------------

(defn crash-path
  "A per-fault crash image path under the session dir."
  [dir thread-id]
  (str dir "/crash-" (or thread-id "unknown") "-" (System/currentTimeMillis) ".jimg"))

(defn snapshot-path
  "The single snapshot image path under the session dir."
  [dir]
  (str dir "/snapshot.jimg"))

(defn world-path
  "The world image path under the session dir."
  [dir]
  (str dir "/world.jimg"))

;; -- Tier 1: post-mortem crash images ----------------------------------------

(defn- ensure-dir! [dir]
  (when (seq dir) (.mkdirs (java.io.File. dir))))

(defn dump-crash!
  "Write a post-mortem crash image for `thread-id` into `dir`. Returns the path,
  or nil when `dir` is empty or the write throws. Never throws: a dump failure
  must not mask the fault it records."
  [dir thread-id payload]
  (try
    (when (seq dir)
      (ensure-dir! dir)
      (let [p (crash-path dir thread-id)]
        (image/dump! p payload)
        p))
    (catch Throwable _ nil)))

;; -- Tier 2: snapshot / restore ----------------------------------------------

(defn snapshot!
  "Dump the live session value `payload` to the session dir as a portable image.
  Returns the path, or nil on failure."
  [dir payload]
  (try
    (when (seq dir)
      (ensure-dir! dir)
      (let [p (snapshot-path dir)]
        (image/dump! p payload)
        p))
    (catch Throwable _ nil)))

(defn restore!
  "Read a value image back. Throws when PATH is missing, not a jolt image, or
  was written by a different runtime."
  [path]
  (image/read-image path))

;; -- Tier 3: world migration -------------------------------------------------

(defonce ^:private world-hooks-installed? (atom false))

(defn install-world-hooks!
  "Register faraday's world-image hooks once. Before a dump the session is
  already durable (persisted each turn), so the quiesce hook is a no-op seam
  operators can replace; after a restore it is the point to reopen stores that
  travelled as stubs. Idempotent."
  []
  (when-not @world-hooks-installed?
    (reset! world-hooks-installed? true)
    (image/add-before-dump-hook! (fn [] nil))
    (image/add-after-restore-hook! (fn [] nil))))

(defn faraday-namespaces
  "The loaded faraday.* namespace names, sorted. Dumping only faraday's own
  namespaces (not its deps, not clojure.*/jolt.*) is what makes a world image a
  portable faraday artifact rather than a dump of the whole runtime."
  []
  (->> (all-ns)
       (map ns-name)
       (map str)
       (filter #(str/starts-with? % "faraday."))
       sort
       vec))

(defn world-dump!
  "Dump faraday's loaded namespaces to `dir`/world.jimg. Returns
  {:path p :stubbed [..]} — the stubs are the open resources that travelled as
  placeholders and need a resolver or resolve-stub! after a restore."
  [dir]
  (install-world-hooks!)
  (ensure-dir! dir)
  (let [p (world-path dir)
        res (image/dump-world! p (faraday-namespaces))]
    {:path p :stubbed (:stubbed res)}))

(defn world-restore!
  "Read a world image and rebind every var it holds. Returns the number of vars
  rebound."
  [path]
  (install-world-hooks!)
  (image/restore-world! path))

(defn world-scan
  "What a world dump would refuse or stub, without writing anything: a vector of
  {:var :path :object :disposition} maps. Empty when everything travels clean."
  []
  (image/scan-world (faraday-namespaces)))

(defn stubs
  "The unresolved stubs from the last world restore (see jolt.image/stubs)."
  []
  (image/stubs))

(defn resolve-stub!
  "Replace an unresolved stub with a live value (see jolt.image/resolve-stub!)."
  [id value]
  (image/resolve-stub! id value))
