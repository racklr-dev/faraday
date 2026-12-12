;; faraday.console-chat-spec — the writ spec for M3's pure core: the flat
;; multi-chat session leaf (faraday.board.chat). A chat is a transcript plus a
;; turn (:running/:done/:interrupted) plus a steer queue; send-message appends
;; the user message and starts the turn, apply-event folds one stream-event into
;; the live render state (completion/error end the turn, the thought rides onto
;; the completion), steer queues into a running turn, interrupt stops it, and
;; the live regions are bounded by the same tail caps the harness stream uses.
;; The console only adapts Ring requests onto this (faraday.console.chat); the
;; board ratom carries the store so wrap-datastar streams every fold.
(ns faraday.console-chat-spec
  (:require [clojure.string :as str]
            [faraday.board.chat :as chat]
            [writ.spec :refer [spec ann law refine graph]]))

(spec faraday.board.chat {:require :tested})

(ann new-store [-> Any])
(ann chat [Any Any -> Any])
(ann add-chat [Any Any -> Any])
(ann send-message [Any Any Any -> Any])
(ann apply-event [Any Any Any -> Any])
(ann steer [Any Any Any -> Any])
(ann interrupt [Any Any -> Any])

(refine Chat [m Any] (map? m))

(graph send-message {})

;; ---- the store ---------------------------------------------------------------

;; the empty store carries no chats
(law new-store-is-empty
  (= {} (:chats (chat/new-store))))

;; a fresh chat: id, title defaults to the id, empty transcript, no turn, no
;; steer queue, no live regions
(law add-chat-yields-a-fresh-chat
  (let [c (chat/chat (chat/add-chat (chat/new-store) "c1") "c1")]
    (and (= "c1" (:id c))
         (= "c1" (:title c))
         (= [] (:messages c))
         (nil? (:turn c))
         (= [] (:steered c))
         (nil? (:thinking c)) (nil? (:answer c)) (nil? (:eval c)) (nil? (:error c)))))

;; re-adding a chat is a no-op: a reload never clobbers a live transcript
(law add-chat-is-idempotent
  (let [s1 (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
        s2 (chat/add-chat s1 "c1")]
    (= (:messages (chat/chat s1 "c1")) (:messages (chat/chat s2 "c1")))))

;; ---- send-message: append the user message, start the turn -------------------

(law send-message-appends-and-starts-the-turn
  (let [c (chat/chat (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hello") "c1")]
    (and (= [{:role :user :content "hello"}] (:messages c))
         (= :running (:turn c))
         (= [] (:steered c))
         (nil? (:thinking c)) (nil? (:answer c)) (nil? (:eval c)) (nil? (:error c)))))

;; ---- apply-event: the fold over the stream-event vocabulary ------------------

(law thinking-chunk-lands-live-and-leaves-the-turn-running
  (let [c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "thinking-chunk" :text "pondering"}) "c1")]
    (and (= "pondering" (:thinking c))
         (= :running (:turn c)))))

(law answer-chunk-lands-live
  (let [c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "answer-chunk" :text "the answer"}) "c1")]
    (= "the answer" (:answer c))))

;; text-chunks accumulate the live tool output, newline-terminated
(law text-chunks-append-the-live-eval
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi"))
        s (chat/apply-event s "c1" {:v 1 :kind "text-chunk" :text "line1"})
        c (chat/chat (chat/apply-event s "c1" {:v 1 :kind "text-chunk" :text "line2"}) "c1")]
    (= "line1\nline2\n" (:eval c))))

;; a completion conjures the assistant card and ends the turn, clearing the
;; live regions
(law completion-conjures-the-assistant-message-and-ends-the-turn
  (let [c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "completion" :text "the answer"}) "c1")]
    (and (= [{:role :user :content "hi"} {:role :assistant :content "the answer"}] (:messages c))
         (= :done (:turn c))
         (nil? (:thinking c)) (nil? (:answer c)))))

;; the thought rides onto the completion it produced, so it stays in the
;; transcript after the live region clears
(law completion-carries-the-thought
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi"))
        s (chat/apply-event s "c1" {:v 1 :kind "thinking-chunk" :text "ponder"})
        c (chat/chat (chat/apply-event s "c1" {:v 1 :kind "completion" :text "ans"}) "c1")
        asst (last (:messages c))]
    (and (= :assistant (:role asst))
         (= "ponder" (:thinking asst)))))

;; a tool call conjures its card and leaves the turn running
(law tool-call-conjures-the-tool-call-message
  (let [c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "tool-call"
                                             :tool-call {:name "run_shell" :args {:argv ["ls"]}}}) "c1")]
    (and (= [{:role :user :content "hi"}
             {:role :tool-call :name "run_shell" :args {:argv ["ls"]}}]
            (:messages c))
         (= :running (:turn c)))))

;; an error records the message, surfaces it, and ends the turn
(law error-records-and-ends-the-turn
  (let [c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "error" :error {:message "boom"}}) "c1")]
    (and (= :done (:turn c))
         (= "boom" (:error c))
         (= {:role :assistant :content "boom"} (last (:messages c))))))

;; a kind the clients do not understand is ignored: transcript and turn untouched
(law unknown-kind-is-ignored
  (let [s (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
        c (chat/chat (chat/apply-event s "c1" {:v 1 :kind "mystery"}) "c1")]
    (and (= (:messages (chat/chat s "c1")) (:messages c))
         (= :running (:turn c)))))

;; ---- steer / interrupt -------------------------------------------------------

(law steer-queues-into-a-running-turn
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi"))
        c (chat/chat (chat/steer s "c1" "and this") "c1")]
    (and (= ["and this"] (:steered c))
         (= :running (:turn c)))))

;; steering a finished chat is a no-op: the queue and the turn are untouched
(law steer-is-a-no-op-off-a-running-turn
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi")
              (chat/apply-event "c1" {:v 1 :kind "completion" :text "done"}))
        c (chat/chat (chat/steer s "c1" "too late") "c1")]
    (and (= [] (:steered c))
         (= :done (:turn c)))))

(law interrupt-ends-a-running-turn-and-clears-the-live-regions
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi")
              (chat/apply-event "c1" {:v 1 :kind "answer-chunk" :text "partial"}))
        c (chat/chat (chat/interrupt s "c1") "c1")]
    (and (= :interrupted (:turn c))
         (nil? (:answer c)))))

;; interrupting a finished chat is a no-op
(law interrupt-is-a-no-op-off-a-running-turn
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi")
              (chat/apply-event "c1" {:v 1 :kind "completion" :text "done"}))
        c (chat/chat (chat/interrupt s "c1") "c1")]
    (= :done (:turn c))))

;; ---- the live-tail caps ------------------------------------------------------

;; a char flood is bounded to the 4000-char tail
(law live-tail-caps-a-char-flood
  (let [flood (apply str (repeat 5000 "x"))
        c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "thinking-chunk" :text flood}) "c1")]
    (<= (count (:thinking c)) 4000)))

;; a long stream is bounded to the 80-line tail
(law live-tail-caps-a-long-stream
  (let [flood (str/join "\n" (repeat 200 "line"))
        c (chat/chat (chat/apply-event (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                                       "c1" {:v 1 :kind "text-chunk" :text flood}) "c1")]
    (<= (count (str/split-lines (:eval c))) 80)))

;; ---- the round trip the scenario names ---------------------------------------

;; send, steer mid-turn, think, complete: the transcript round-trips with the
;; steered update queued and the thought carried onto the answer
(law a-chat-round-trips-with-steered-updates
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hello"))
        s (chat/steer s "c1" "steer me")
        s (chat/apply-event s "c1" {:v 1 :kind "thinking-chunk" :text "thinking"})
        c (chat/chat (chat/apply-event s "c1" {:v 1 :kind "completion" :text "hi there"}) "c1")]
    (and (= [{:role :user :content "hello"}
             {:role :assistant :content "hi there" :thinking "thinking"}]
            (:messages c))
         (= ["steer me"] (:steered c))
         (= :done (:turn c)))))
