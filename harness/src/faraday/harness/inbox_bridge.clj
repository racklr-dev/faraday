;; faraday.harness.inbox-bridge — the bus <-> durable-inbox bridge (work
;; scheduler sched-1-t2).
;;
;; The bus (faraday.bus) is the live seam; the inbox table (harness.db) is the
;; durable queue. This glues them in the two directions of the inbox/outbox
;; pattern:
;;
;; - attach! installs a :inbox/enqueue subscriber that lands each message into
;;   the durable inbox, writing through faraday.harness/inbox-add! — so every
;;   stored message passed the verified pure core (faraday.harness.inbox /
;;   faraday.work-scheduler-spec). A malformed message is refused (inbox-add!
;;   throws; the bus swallows per-subscriber errors), so a publisher is never
;;   broken by a bad message.
;;
;; - emit! publishes :outbox/message — the live report seam the router (epic 3)
;;   and the observability views (epic 5) read to see messages move.
;;
;; The router composes these: it reads run/report events, then enqueues through
;; :inbox/enqueue (durable, for the target workflow to drain on its wake path —
;; sched-1-t4) and reports through emit! (:outbox/message).
(ns faraday.harness.inbox-bridge
  (:require [faraday.bus :as bus]
            [faraday.harness :as h]))

(defn attach!
  "Install the bus->inbox bridge: a :inbox/enqueue subscriber that lands each
  message into the durable inbox (harness.db). The event payload is
  {:message envelope :opts {...}} — exactly what inbox-add! expects. Returns
  the sub-id; re-attaching replaces the prior subscriber (idempotent)."
  [h]
  (bus/subscribe! :inbox/enqueue
                  (fn [ev]
                    (let [{:keys [message opts]} (:payload ev)]
                      (h/inbox-add! h {:message message :opts (or opts {})})))
                  ::inbox-bridge))

(defn emit!
  "Publish a message onto the outbox (:outbox/message) — the live report seam.
  :cause optionally traces the event that produced the message. Returns the bus
  event."
  [message & {:keys [cause]}]
  (bus/publish! :outbox/message {:message message :cause cause}))
