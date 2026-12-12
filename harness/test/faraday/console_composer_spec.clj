;; faraday.console-composer-spec — the writ spec for M4's pure core: the
;; composer leaf (faraday.board.composer). A composer is the per-chat draft,
;; the attachments riding the next prompt, and the tool approval the composer
;; surfaces: set-draft types the draft, attach conjoins the {:kind :path}
;; pair, request-approval surfaces the request (:status :pending) with the
;; draft and the attachments riding through untouched, and resolve-approval
;; settles the status to the verdict. Every store operation is total on any
;; input (a stray store normalises to a fresh one). The console only adapts
;; Ring requests onto this (faraday.console.composer); the board ratom
;; carries the store so wrap-datastar streams every change.
(ns faraday.console-composer-spec
  (:require [faraday.board.composer :as comp]
            [writ.spec :refer [spec ann law refine graph]]))

(spec faraday.board.composer {:require :tested})

(ann new-store [-> Any])
(ann composer [Any Any -> Any])
(ann set-draft [Any Any Any -> Any])
(ann attach [Any Any Any Any -> Any])
(ann request-approval [Any Any Any -> Any])
(ann resolve-approval [Any Any Any -> Any])

(refine Composer [m Any] (map? m))

(graph request-approval {})

;; ---- the store -------------------------------------------------------------------

;; the empty store carries no composers
(law new-store-is-empty
  (= {} (:composers (comp/new-store))))

;; a chat with no composer yet names none
(law composer-of-an-unknown-chat-is-nil
  (nil? (comp/composer (comp/new-store) "c1")))

;; ---- the draft -------------------------------------------------------------------

;; typing a draft yields a fresh composer carrying it: no attachments, no approval
(law set-draft-yields-a-fresh-composer
  (let [c (comp/composer (comp/set-draft (comp/new-store) "c1" "draft text") "c1")]
    (and (= "draft text" (:draft c))
         (= [] (:attachments c))
         (nil? (:approval c)))))

;; a new draft replaces the old one wholesale
(law set-draft-replaces-the-draft
  (let [s (comp/set-draft (comp/new-store) "c1" "old")
        c (comp/composer (comp/set-draft s "c1" "new") "c1")]
    (= "new" (:draft c))))

;; a draft set on a stray store lands in a fresh one: nothing crashes
(law set-draft-is-total-on-a-stray-store
  (let [c (comp/composer (comp/set-draft {:nope 1} "c1" "x") "c1")]
    (= "x" (:draft c))))

;; ---- the attachments ---------------------------------------------------------------

;; an attachment joins the composer as a {:kind :path} pair riding the next prompt
(law attach-conjoins-the-attachment
  (let [c (comp/composer (comp/attach (comp/new-store) "c1" :file "notes.md") "c1")]
    (= [{:kind :file :path "notes.md"}] (:attachments c))))

;; attachments accumulate, in order
(law attachments-accumulate
  (let [s (comp/attach (comp/new-store) "c1" :file "a.md")
        c (comp/composer (comp/attach s "c1" :image "b.png") "c1")]
    (= [{:kind :file :path "a.md"} {:kind :image :path "b.png"}] (:attachments c))))

;; an attachment on a stray store lands in a fresh one: nothing crashes
(law attach-is-total-on-a-stray-store
  (let [c (comp/composer (comp/attach {:nope 1} "c1" :file "notes.md") "c1")]
    (= [{:kind :file :path "notes.md"}] (:attachments c))))

;; ---- the tool approval ----------------------------------------------------------------

;; a requested approval surfaces as :pending, carrying the tool and its args
(law request-approval-surfaces-the-pending-approval
  (let [c (comp/composer (comp/request-approval (comp/new-store) "c1"
                                                {:tool "run_shell" :args {:argv ["ls"]}}) "c1")]
    (= {:tool "run_shell" :args {:argv ["ls"]} :status :pending} (:approval c))))

;; the approval request keeps the draft and the attachments riding through
;; untouched - the composer holds what the operator typed while the turn waits
(law request-approval-keeps-the-draft-and-the-attachments
  (let [s (-> (comp/new-store)
              (comp/set-draft "c1" "draft text")
              (comp/attach "c1" :context "notes.md"))
        c (comp/composer (comp/request-approval s "c1" {:tool "run_shell"}) "c1")]
    (and (= "draft text" (:draft c))
         (= [{:kind :context :path "notes.md"}] (:attachments c))
         (= :pending (get-in c [:approval :status])))))

;; a new request replaces the approval before it
(law request-approval-replaces-a-prior-approval
  (let [s (comp/request-approval (comp/new-store) "c1" {:tool "first"})
        c (comp/composer (comp/request-approval s "c1" {:tool "second"}) "c1")]
    (= "second" (:tool (:approval c)))))

;; a request that is not a map surfaces nothing: a stray value never crashes the
;; composer
(law request-approval-of-a-non-map-surfaces-nothing
  (let [c (comp/composer (comp/request-approval (comp/new-store) "c1" "stray") "c1")]
    (nil? (:approval c))))

;; ---- resolving ---------------------------------------------------------------------------

;; approving settles the pending approval to :approved, the draft untouched
(law resolve-approval-approved-settles-the-approval
  (let [s (-> (comp/new-store)
              (comp/set-draft "c1" "hi")
              (comp/request-approval "c1" {:tool "run_shell"})
              (comp/resolve-approval "c1" :approved))
        c (comp/composer s "c1")]
    (and (= :approved (get-in c [:approval :status]))
         (= "hi" (:draft c)))))

;; a string verdict settles too: the verdict lifts to a keyword
(law resolve-approval-takes-a-string-verdict
  (let [s (-> (comp/new-store)
              (comp/request-approval "c1" {:tool "run_shell"})
              (comp/resolve-approval "c1" "denied"))
        c (comp/composer s "c1")]
    (= :denied (get-in c [:approval :status]))))

;; resolving a chat with no approval is a no-op: the store is untouched
(law resolve-approval-is-a-no-op-without-an-approval
  (let [s (comp/new-store)]
    (= s (comp/resolve-approval s "c1" :approved))))

;; resolving on a stray store normalises to a fresh one: nothing crashes
(law resolve-approval-is-total-on-a-stray-store
  (= (comp/new-store) (comp/resolve-approval {:nope 1} "c1" :approved)))

;; ---- the round trip the scenario names ----------------------------------------------------

;; draft, attach, request: the composer surfaces the approval with the attached
;; context and the draft riding through
(law a-composer-round-trips-the-scenario
  (let [s (-> (comp/new-store)
              (comp/set-draft "c1" "draft text")
              (comp/attach "c1" :context "notes.md")
              (comp/request-approval "c1" {:tool "run_shell" :args {:argv ["ls"]}}))
        c (comp/composer s "c1")]
    (and (= {:tool "run_shell" :args {:argv ["ls"]} :status :pending} (:approval c))
         (= "draft text" (:draft c))
         (= [{:kind :context :path "notes.md"}] (:attachments c)))))
