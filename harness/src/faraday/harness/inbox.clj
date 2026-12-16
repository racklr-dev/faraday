;; faraday.harness.inbox — the work scheduler's pure message/inbox core.
;;
;; The inbox/outbox seam's data with no DB and no bus: the message envelope
;; (the one shape inbox and outbox speak), its validation, the coalescing key,
;; and the drain plan. Pure over data maps so writ can state their laws
;; (faraday.work-scheduler-spec) BEFORE the durable inbox table (sched-1-t1)
;; and the bus bridge (sched-1-t2) land on top — the graphs are solid, checked
;; data structures first, code after. The DB table and bus bridge only ferry
;; data between the harness DB / bus and these fns.
(ns faraday.harness.inbox)

(def envelope-keys
  "The message envelope's required keys — the one shape inbox/outbox speaks."
  [:id :ts :from :to :kind :payload])

(defn valid-message?
  "Is m a well-formed message: a map carrying every envelope key, a present
  :kind, and a present :to (a workflow/watch/chat destination). Malformed
  messages are refused, never enqueued — the router gates its output on this."
  [m]
  (and (map? m)
       (every? #(contains? m %) envelope-keys)
       (some? (:kind m))
       (some? (:to m))))

(defn coalesce-key
  "The key two messages coalesce on: [:to :kind :payload-key]. Same key means
  the same directive; the bounded inbox keeps one (backpressure), so a
  high-frequency trigger cannot flood the queue."
  [m]
  [(:to m) (:kind m) (:payload-key m)])

(defn drain-plan
  "PURE: the messages to fold into `to`'s run input — pending rows addressed
  to `to`, oldest first (by :ts then :id). A paused bus drains nothing: the
  messages are kept, never lost, and drain on resume. `rows` are inbox rows
  (a message map plus a :status of :pending | :drained | :coalesced)."
  [rows to paused?]
  (when-not paused?
    (->> rows
         (filter (fn [r] (= to (:to r))))
         (filter (fn [r] (= :pending (:status r))))
         (sort-by (juxt :ts :id))
         vec)))
