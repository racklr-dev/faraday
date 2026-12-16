;; faraday.harness.session — the chat's durable session layer.
;; A session is a thread-id plus the faraday stores the agent loop already uses:
;; the ledger (append-only thread history), the memo (content-addressed), and
;; the two-tier memory (FTS5 + durable checkpoint/resume + post-session
;; extract!). persist! appends every transcript entry to the ledger and
;; checkpoints the transcript under the thread-id; resume reads it back; close!
;; runs the post-session orchestrator so learnings become salient facts.
(ns faraday.harness.session
  (:require [clojure.string :as str]
            [faraday.ledger :as ledger]
            [faraday.memo :as memo]
            [faraday.memory :as memory]))

(defn open
  "Open the session stores for a project root. Returns {:ledger :memo :memory
  :dir}. Idempotent; creates .faraday/session/ on first use."
  [root]
  (let [dir (str root "/.faraday/session")
        l (ledger/new-ledger {:path (str dir "/ledger.db")})
        m (memo/new-memo {:path (str dir "/memo")})
        mem (memory/new-memory {:path (str dir "/memory.db") :ledger l :memo m})]
    {:ledger l :memo m :memory mem :dir dir}))

(defn default-thread-id
  "A fresh thread id per invocation. Run faraday chat without --thread and you
  get a new conversation; pass --thread <id> (printed on exit) to resume one."
  []
  (str "chat-" (java.util.UUID/randomUUID)))

(defn short-thread-id
  "The trailing 8 chars of a thread id — the compact form the footer prints and
  --thread accepts for resume. A full `chat-<uuid>` id is also accepted as-is;
  this only shortens it for display."
  [thread-id]
  (let [t (str (or thread-id ""))]
    (subs t (max 0 (- (count t) 8)))))

(defn resolve-thread
  "Resolve a full or short thread id to the full id. `id` may be the full
  `chat-<uuid>`, or a short suffix (with an optional leading `#`, as the footer
  prints). Returns the full id on a unique match, nil when nothing matches, and
  throws when the short id is ambiguous."
  [stores id]
  (let [id (str/trim (str (or id "")))
        id (if (str/starts-with? id "#") (subs id 1) id)]
    (when (seq id)
      (let [matches (filter #(str/ends-with? % id)
                            (or (seq (memory/list-threads (:memory stores))) []))]
        (cond
          (empty? matches) nil
          (= 1 (count matches)) (first matches)
          :else (throw (ex-info (str "thread id " (pr-str id) " is ambiguous; it matches "
                                     (str/join ", " (sort matches))
                                     ". Use more of the id.")
                                {:faraday.session/ambiguous-id true
                                 :matches (vec (sort matches))})))))))

(defn- entry->msg [thread-id parent-id idx e]
  {:v 1
   :thread-id thread-id
   :parent-id parent-id
   :msg-id (str thread-id "-" idx)
   :kind (case (:role e)
           :user "user-input"
           :tool-result "system"
           :tool-call "yield"
           :assistant "yield"
           "system")
   :payload e})

(defn checkpoint!
  "Durably checkpoint the full transcript under thread-id (the identity key for
  resume) without appending to the ledger. Used at rotation: the new thread
  resumes from the full transcript while its ledger records only the compacted
  marker plus the entries that follow."
  [stores thread-id messages]
  (memory/checkpoint! (:memory stores) thread-id messages)
  messages)

(defn persist!
  "Append transcript entries [from ..) to the ledger (idempotent by msg-id) and
  checkpoint the full transcript under thread-id. :parent-id (nil at the root)
  is stamped on every appended message, so a rotated thread's entries carry the
  parent chain. Returns the transcript."
  ([stores thread-id messages]
   (persist! stores thread-id messages :from 0 :parent-id nil))
  ([stores thread-id messages & {:keys [from parent-id]}]
   (let [from (or from 0)]
     (doseq [[i e] (map-indexed vector (drop from messages))]
       (let [idx (+ from i)]
         (try (ledger/append! (:ledger stores)
                              (entry->msg thread-id parent-id idx e))
              (catch Exception _ nil)))))
   (memory/checkpoint! (:memory stores) thread-id messages)
   messages))

(defn rotate!
  "Mint a new thread continuing old-thread-id: append a 'compacted' system
  Thread Message (parent-id = old-thread-id) to the ledger and remember the
  old->new link in a durable pointer. The ledger is authoritative: 'context got
  compacted' is an append, not a silent mutation. Returns the new thread id;
  the caller then checkpoints the full transcript under it."
  [stores old-thread-id]
  (let [ledger' (:ledger stores)
        new-id (default-thread-id)
        msg {:v 1
             :thread-id new-id
             :parent-id old-thread-id
             :msg-id (str new-id "-compacted")
             :kind "system"
             :ts (str (java.time.Instant/now))
             :payload {:event "compacted"
                       :data {:from-thread-id old-thread-id
                              :new-thread-id new-id}}}]
    (ledger/append! ledger' msg)
    (ledger/put-pointer! ledger' (str "parent:" new-id) old-thread-id)
    new-id))

(defn parent-of
  "The thread thread-id continues from (its rotation parent), or nil at the
  root."
  [stores thread-id]
  (ledger/pointer (:ledger stores) (str "parent:" thread-id)))

(defn resume
  "The checkpointed transcript for thread-id, or nil."
  [stores thread-id]
  (memory/restore (:memory stores) thread-id))

(defn list-sessions
  "The sessions this store holds, oldest activity first: [{:id :short :turns}].
  The picker's This-folder tab lists these."
  [stores]
  (mapv (fn [t]
          {:id (:thread-id t) :short (short-thread-id (:thread-id t)) :turns (:last-seq t)})
        (ledger/threads (:ledger stores))))

(defn all-sessions
  "Every session under `root` and its sibling project roots (each
  <root>/.faraday/session/ledger.db), oldest first, tagged with :folder — the
  picker's All tab. Capped at 200 so a huge tree cannot flood the sheet."
  [root]
  (let [parent (or (.getParent (java.io.File. root)) root)
        dirs (into [root]
                   (keep (fn [d]
                           (let [p (str d "/.faraday/session/ledger.db")]
                             (when (.exists (java.io.File. p)) d)))
                         (try (seq (.listFiles (java.io.File. parent)))
                              (catch Exception _ nil))))]
    (take 200
         (mapcat (fn [d]
                  (let [st (open d)]
                    (mapv (fn [s] (assoc s :folder d)) (list-sessions st))))
                 dirs))))

(defn salient
  "The remembered (salient) facts for thread-id: a map fact-key -> value."
  [stores thread-id]
  (memory/salient (:memory stores) thread-id))

(defn history
  "The thread's ledger history (transcript entries in order)."
  [stores thread-id]
  (mapv :payload (ledger/history (:ledger stores) thread-id)))

(defn close!
  "Run the post-session orchestrator over thread-id, then close the memory
  index. Returns the extracted learnings."
  [stores thread-id]
  (try (memory/extract! (:memory stores) thread-id)
       (finally (memory/close! (:memory stores)))))
