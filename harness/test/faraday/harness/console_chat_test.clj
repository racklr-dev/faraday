;; faraday.harness.console-chat-test — pin M3 (nc-D613): the flat multi-chat
;; session leaf (faraday.board.chat). Two proofs here: the LOCKSTEP CANARY pins
;; the leaf's own fold-event against faraday.harness.stream/fold-event over a
;; battery of stream-events (the two folds can never drift — board may not
;; require harness, so the leaf carries its own copy and this test holds them
;; together), and the round-trip drives send/steer/stream through the store the
;; way the scenario names.
(ns faraday.harness.console-chat-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.board.chat :as chat]
            [faraday.harness.stream :as stream]))

;; the event battery the two folds must agree on: every kind, the thought
;; carried onto the completion, a tool call, an error, an unknown kind ignored.
(def events
  [{:v 1 :kind "thinking-chunk" :text "pondering"}
   {:v 1 :kind "answer-chunk" :text "the answer"}
   {:v 1 :kind "text-chunk" :text "line1"}
   {:v 1 :kind "tool-call" :tool-call {:name "run_shell" :args {:argv ["ls"]}}}
   {:v 1 :kind "thinking-chunk" :text "more thought"}
   {:v 1 :kind "completion" :text "done"}
   {:v 1 :kind "error" :error {:message "boom"}}
   {:v 1 :kind "mystery"}])

(deftest fold-event-lockstep-with-harness-stream
  ;; the leaf's fold-event is private (a helper); the public apply-event is the
  ;; fold, so drive both folds through the store and compare the render state.
  ;; To compare directly we fold the same events through harness fold-event on a
  ;; bare render state and through the leaf's apply-event on a chat, then read
  ;; the leaf's render keys.
  (let [harness-state (reduce stream/fold-event
                              {:messages [] :thinking nil :answer nil :eval nil :error nil}
                              events)
        store (reduce (fn [s e] (chat/apply-event s "c1" e))
                      (chat/send-message (chat/add-chat (chat/new-store) "c1") "c1" "hi")
                      events)
        c (chat/chat store "c1")]
    ;; the leaf's messages carry the user message the store prepends; the
    ;; harness fold starts empty, so compare the leaf's folded transcript (the
    ;; messages after the user one) against the harness fold's full output.
    (is (= (vec (:messages harness-state))
           (vec (rest (:messages c))))
        "the leaf's folded messages match the harness fold event-for-event")
    (is (= (:thinking harness-state) (:thinking c))
        "the live thinking region agrees")
    (is (= (:answer harness-state) (:answer c))
        "the live answer region agrees")
    (is (= (:eval harness-state) (:eval c))
        "the live eval region agrees")
    (is (= (:error harness-state) (:error c))
        "the error surface agrees")))

(deftest a-chat-round-trips-through-the-store
  ;; send, steer mid-turn, think, complete: the transcript round-trips with the
  ;; steered update queued and the thought carried onto the answer; a steer off
  ;; a finished turn and an interrupt of a finished turn are no-ops.
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hello"))
        s (chat/steer s "c1" "steer me")
        s (chat/apply-event s "c1" {:v 1 :kind "thinking-chunk" :text "thinking"})
        s (chat/apply-event s "c1" {:v 1 :kind "completion" :text "hi there"})
        c (chat/chat s "c1")]
    (is (= [{:role :user :content "hello"}
            {:role :assistant :content "hi there" :thinking "thinking"}]
           (:messages c))
        "the transcript round-trips with the thought carried onto the answer")
    (is (= ["steer me"] (:steered c)) "the steer queued mid-turn")
    (is (= :done (:turn c)) "the completion ended the turn"))
  ;; a steer and an interrupt off a finished turn are no-ops
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi")
              (chat/apply-event "c1" {:v 1 :kind "completion" :text "done"}))
        c (chat/chat (chat/interrupt (chat/steer s "c1" "too late") "c1") "c1")]
    (is (= :done (:turn c)) "steering and interrupting a finished turn are no-ops")
    (is (= [] (:steered c)) "the steer queue is untouched"))
  ;; interrupting a running turn ends it and clears the live regions
  (let [s (-> (chat/new-store) (chat/add-chat "c1") (chat/send-message "c1" "hi")
              (chat/apply-event "c1" {:v 1 :kind "answer-chunk" :text "partial"}))
        c (chat/chat (chat/interrupt s "c1") "c1")]
    (is (= :interrupted (:turn c)) "interrupting a running turn ends it")
    (is (nil? (:answer c)) "the live answer region is cleared")))

(let [s (clojure.test/run-tests 'faraday.harness.console-chat-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
