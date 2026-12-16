;; faraday.work-scheduler-spec — writ laws for the work scheduler's pure
;; message/inbox core (faraday.harness.inbox). Spec-first: these laws are the
;; formal check that the inbox/outbox message data structures are solid BEFORE
;; the durable inbox table (sched-1-t1) and the bus bridge (sched-1-t2) land on
;; top of them. The message envelope, its validation, the coalescing key, and
;; the drain plan are the data the whole router/watch/feedback stack speaks.
(ns faraday.work-scheduler-spec
  (:require [faraday.harness.inbox :as inbox]
            [writ.spec :refer [spec ann law]]))

(spec faraday.harness.inbox {:require :tested})

(ann valid-message? [Any -> Any])
(ann coalesce-key [Any -> Any])
(ann drain-plan [(Vec Any) Any Any -> Any])

;; -- the message envelope is a solid, checked data structure ------------------

;; a message carrying every envelope key, a kind, and a destination is valid
(law well-formed-message-is-valid
  (true? (inbox/valid-message? {:id 1 :ts 100 :from :router :to :workflow/drain
                                :kind :directive :payload {:x 1} :cause nil})))

;; a message missing an envelope key is not valid — never enqueued
(law incomplete-message-is-invalid
  (false? (inbox/valid-message? {:id 1 :ts 100 :from :router :to :workflow/drain
                                 :kind :directive})))

;; a message with no :kind at all is not valid
(law kindless-message-is-invalid
  (false? (inbox/valid-message? {:id 1 :ts 100 :from :router :to :workflow/drain
                                 :payload {:x 1}})))

;; a message whose :kind is present but nil is not valid — the kind must be
;; real, not merely a key in the map (exercises the some? :kind branch alone)
(law nil-kind-message-is-invalid
  (false? (inbox/valid-message? {:id 1 :ts 100 :from :router :to :workflow/drain
                                 :kind nil :payload {:x 1} :cause nil})))

;; -- coalescing: the same directive keys together -----------------------------

;; the same directive coalesces even when the envelope (id/ts) differs — the
;; backpressure property: what matters is the directive identity, not the copy
(law same-directive-different-envelope-coalesces
  (= (inbox/coalesce-key {:id 1 :ts 100 :to :workflow/drain :kind :wake :payload-key "t1"})
     (inbox/coalesce-key {:id 2 :ts 200 :to :workflow/drain :kind :wake :payload-key "t1"})))

;; a different destination is a different directive — no coalescing
(law different-destination-does-not-coalesce
  (not= (inbox/coalesce-key {:to :workflow/a :kind :wake :payload-key "k"})
        (inbox/coalesce-key {:to :workflow/b :kind :wake :payload-key "k"})))

;; -- the drain plan: wake path, pause safety, isolation ----------------------

;; a paused bus drains nothing — messages are kept, never lost
(law paused-drains-nothing
  (empty? (inbox/drain-plan [{:id 1 :ts 100 :to :workflow/drain :status :pending}]
                            :workflow/drain true)))

;; pending messages addressed to the workflow drain, oldest first
(law drain-returns-pending-addressed-oldest-first
  (= [1 2]
     (map :id (inbox/drain-plan [{:id 2 :ts 200 :to :workflow/drain :status :pending}
                                 {:id 1 :ts 100 :to :workflow/drain :status :pending}]
                                :workflow/drain false))))

;; messages addressed to another workflow do not drain (isolation)
(law other-workflow-messages-do-not-drain
  (empty? (inbox/drain-plan [{:id 1 :ts 100 :to :workflow/other :status :pending}]
                            :workflow/drain false)))

;; already-drained messages do not drain again (at-most-once folding)
(law drained-messages-do-not-drain-again
  (empty? (inbox/drain-plan [{:id 1 :ts 100 :to :workflow/drain :status :drained}]
                            :workflow/drain false)))
