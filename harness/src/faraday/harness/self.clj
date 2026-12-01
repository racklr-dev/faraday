;; faraday.harness.self — the self-improving harness's safety seam.
;;
;; eval_self lets the agent redefine faraday's own functions live. That power
;; needs a fail-fast gate: a self-edit is only *persisted* when the harness
;; still works afterwards. validate-harness! runs canary forms (the harness's
;; core invariants) and throws on the first break; checkpoint! then writes the
;; evolved harness to an epoch-named world image so a bad edit can be rolled
;; back to the last good epoch.
(ns faraday.harness.self
  (:require [faraday.harness.image :as image]
            [faraday.harness.tools :as tools]
            [faraday.harness.commands :as commands]
            [faraday.harness.exec :as exec]
            [faraday.agent.mw :as mw]
            [clojure.java.io :as io]))

(def canary-forms
  "Forms that must eval without throwing for the harness to count as healthy.
  A broken eval_self trips one of these before it is checkpointed."
  '[(count faraday.harness.tools/tool-specs)
    (count (faraday.harness.commands/commands))
    (boolean (resolve 'faraday.harness.exec/host-exec))
    (boolean (resolve 'faraday.agent.mw/compile-step-fn))])

(defn validate-harness!
  "Run the canary forms. Returns :healthy, or throws on the first broken one —
  fail fast, so a self-edit that breaks the harness is never persisted."
  []
  (doseq [form canary-forms]
    (eval form))
  :healthy)

(defn checkpoint!
  "World-dump the harness to dir/world.jimg and copy it to a timestamped epoch
  world-<ts>.jimg for rollback. Returns {:path p :epoch e :stubbed s}."
  [dir]
  (let [res (image/world-dump! dir)
        p (:path res)
        epoch (str dir "/world-" (System/currentTimeMillis) ".jimg")]
    (io/copy (io/file p) (io/file epoch))
    {:path p :epoch epoch :stubbed (:stubbed res)}))

(defn list-epochs
  "The checkpointed epoch images under dir, newest first."
  [dir]
  (->> (file-seq (io/file dir))
       (map #(.getName %))
       (filter #(re-matches #"world-\d+\.jimg" %))
       (sort)
       reverse
       vec))
