;; faraday.harness.self — the self-improving harness's safety seam.
;;
;; eval_self lets the agent redefine faraday's own functions live. That power
;; needs a fail-fast gate: a self-edit is only *persisted* when the harness
;; still works afterwards. validate-harness! runs canary forms (the harness's
;; core invariants) and throws on the first break; checkpoint! then writes the
;; evolved harness to an epoch-named world image so a bad edit can be rolled
;; back to the last good epoch.
(ns faraday.harness.self
  (:require [faraday.bus :as bus]
            [faraday.harness.image :as image]
            [faraday.harness.tools :as tools]
            [faraday.harness.commands :as commands]
            [faraday.harness.exec :as exec]
            [faraday.agent.mw :as mw]
            [clojure.string :as str]
            [clojure.edn :as edn]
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
    (bus/publish! :image/checkpoint {:path p :epoch epoch})
    {:path p :epoch epoch :stubbed (:stubbed res)}))

;; -- generations: numbered world-dump seals, nodecode /generations style -----

(defn- gens-dir [dir] (str dir "/generations"))

(defn generations
  "Sealed generations under dir/generations, oldest first."
  [dir]
  (let [gd (io/file (gens-dir dir))]
    (when (.isDirectory gd)
      (->> (file-seq gd)
           (filter #(.isFile %))
           (keep #(try (read-string (slurp %)) (catch Exception _ nil)))
           (sort-by :n)
           vec))))

(defn seal-generation!
  "World-dump the harness and seal it as numbered generation n under
  dir/generations/<n>.json (like nodecode's ~/.nodecode/generations). Optional
  :metrics rides in the manifest so a sealed generation remembers the run that
  proved it. Returns the manifest {:n :epoch :ts :note :metrics}. Publishes
  :image/generation-sealed."
  [dir note & {:keys [metrics]}]
  (let [gd (gens-dir dir)]
    (.mkdirs (io/file gd))
    (let [n (inc (apply max 0 (conj (map :n (generations dir)) 0)))
          res (checkpoint! dir)
          man {:n n :epoch (:epoch res) :ts (System/currentTimeMillis) :note note
               :metrics metrics}]
      (spit (str gd "/" n ".json") (pr-str man))
      (bus/publish! :image/generation-sealed man)
      man)))

(defn rollback-generation!
  "Restore generation n's epoch image over dir/world.jimg. Returns the path,
  or nil when n is not sealed. Publishes :image/generation-rolled-back."
  [dir n]
  (when-let [man (some #(when (= (:n %) n) %) (generations dir))]
    (io/copy (io/file (:epoch man)) (io/file (str dir "/world.jimg")))
    (bus/publish! :image/generation-rolled-back {:n n :epoch (:epoch man)})
    (:epoch man)))

(defn list-epochs
  "The checkpointed epoch images under dir, newest first."
  [dir]
  (->> (file-seq (io/file dir))
       (map #(.getName %))
       (filter #(re-matches #"world-\d+\.jimg" %))
       (sort)
       reverse
       vec))

(defn reflection-prompt
  "Build the 'distill an improvement' prompt from a turn's transcript. The
  improvement is a STRUCTURED note (summary + problem + reason + pathway +
  commands + examples) so a fresh instance or a compressed context can pick up
  the working pathway and run it without re-deriving it."
  [entries]
  (str "The agent's turn just ended badly (it faulted or stalled). "
       "Below is the transcript: the agent's tool calls, their results, and any "
       "operator guidance. Produce a STRUCTURED improvement note so a fresh "
       "instance or a compressed context can pick up the working pathway and "
       "run it directly, without re-deriving it.\n\n"
       "Return ONLY an EDN map with these keys:\n"
       "  :summary  — one imperative sentence (the quick-recall line)\n"
       "  :problem  — what went wrong (the hangup)\n"
       "  :reason   — why the suggested pathway is the right one\n"
       "  :pathway  — the imperative steps to take instead\n"
       "  :commands — a vector of the exact tool calls / slash commands to run, e.g. [\"sandbox_status\"] or [\"/allow github.com:443\"]\n"
       "  :examples — a vector of one concrete worked example each\n"
       "Do not add prose, code fences, or commentary — just the map.\n\n"
       "Transcript:\n"
       (str/join "\n" (map pr-str entries))))

;; -- structured improvement notes ---------------------------------------------
;; A lesson is more than a one-liner: it carries the commands to run, worked
;; examples, and the reason, so a fresh/compressed context can re-hook it fast.
;; Notes live under .faraday/improvements/<id>.edn (durable, inspectable); the
;; :summary is what rides every request as a cell.

(defn improvement-dir [root] (str root "/.faraday/improvements"))

(defn- note-id [note]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes (str (:summary note) "|" (:pathway note)) "UTF-8"))]
    (apply str (map (fn [b] (format "%02x" (bit-and (int b) 0xff))) (take 6 bs)))))

(defn add-improvement!
  "Persist a structured improvement note to .faraday/improvements/<id>.edn and
  return it (with :id and :ts filled)."
  [root note]
  (let [note (merge {:source :hangup :kind :pathway :health 0 :status :active} note)
        note (assoc note :id (note-id note) :ts (str (System/currentTimeMillis)))
        f (str (improvement-dir root) "/" (:id note) ".edn")]
    (.mkdirs (io/file (improvement-dir root)))
    (spit f (pr-str note))
    note))

(defn list-improvements
  "All persisted improvement notes, oldest first."
  [root]
  (let [d (io/file (improvement-dir root))]
    (if-not (.isDirectory d)
      []
      (->> (.listFiles d)
           (filter #(str/ends-with? (.getName %) ".edn"))
           (keep #(try (clojure.edn/read-string (slurp %)) (catch Exception _ nil)))
           (sort-by :ts)
           vec))))

(defn show-improvement
  "One improvement note by id, or nil."
  [root id]
  (let [f (io/file (str (improvement-dir root) "/" id ".edn"))]
    (when (.isFile f)
      (try (clojure.edn/read-string (slurp f)) (catch Exception _ nil)))))

(declare active-improvement?)

(defn improvement-summaries
  "The one-line summaries (with ids) that ride every request. Disabled notes
  (accumulated negative reward) are omitted — the harness stops leaning on a
  repeatedly-corrected belief."
  [root]
  (mapv (fn [n] (str "[" (:id n) "] " (:summary n)))
        (filter active-improvement? (list-improvements root))))

;; -- note health / negative reward (P6) -------------------------------------
;; A note the operator keeps correcting is a bad belief: accumulate NEGATIVE
;; reward (health), and past quench-threshold it is DISABLED (not deleted),
;; with a reason, so the harness stops leaning on it. The signal source is the
;; operator's intervention (edit/remove/repeated refusal); the mechanism is
;; pure and testable here.

(def quench-threshold
  "How many negative-reward hits a note takes before it is disabled."
  -3)

(defn quench-note
  "Negative reward for a note: decrement :health; at or past quench-threshold
  mark it :disabled with the reason. Returns the updated note (pure)."
  [note & [reason]]
  (let [health (dec (long (or (:health note) 0)))]
    (cond-> (assoc note :health health)
      (<= health quench-threshold)
      (assoc :status :disabled
             :disabled-reason (or reason "repeatedly corrected by the operator")))))

(defn active-improvement?
  "True unless the note has been disabled by accumulated negative reward."
  [note]
  (not= :disabled (:status note)))

(defn quench-improvement!
  "Persist a negative reward against note id: quench it and write it back.
  Returns the updated note; a missing id is a no-op (nil)."
  [root id reason]
  (when-let [note (show-improvement root id)]
    (let [note' (quench-note note reason)]
      (spit (str (improvement-dir root) "/" id ".edn") (pr-str note'))
      note')))

(defn parse-note
  "Extract the EDN map from a model's reflection reply (tolerates prose and code
  fences around it). Returns the note map or nil."
  [text]
  (let [text (str/trim (str text))
        start (str/index-of text "{")
        end (str/last-index-of text "}")]
    (when (and start end (> end start))
      (try (clojure.edn/read-string (subs text start (inc end)))
           (catch Exception _ nil)))))
