;; faraday console chat handler test (M3, nc-D613): the chat round-trips through
;; the handler. Hermetic - no KVM, no server, no model: the handler, the board
;; ratom's chat store, a seeded session, and a fake call seam that returns a
;; scripted turn. Proves the door guards /chat (CSRF), a message round-trips
;; (send + the seam's events fold into the store, the thought carried onto the
;; completion), steering queues into a running turn and is a no-op off a
;; finished one, and the SSE render carries the transcript.
(ns faraday.chat-test
  (:require [faraday.console.handler :as handler]
            [faraday.console.chat :as chat]
            [faraday.board.session :as bs]
            [faraday.board :as board]
            [faraday.board.views.glimmer :as gv]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))
(defn check-true [label got] (check label true (boolean got)))

;; -- the door: /chat is a state-changing route, so it is protected -------------
(reset! handler/session-atom nil)
(check "no session -> /chat 403" 403
       (:status (handler/handler {:uri "/chat" :headers {"host" "127.0.0.1"}})))

(def session (bs/seed-session "m3-chat-test"))
(def csrf (:csrf-token session))
(def host {"host" "127.0.0.1" "x-csrf-token" csrf})
(reset! handler/session-atom session)

(check "/chat without the csrf token -> 403" 403
       (:status (handler/handler {:uri "/chat" :query-string "chat-id=x&text=y"
                                  :headers {"host" "127.0.0.1"}})))

;; -- the fake call seam: a scripted turn, branched so one chat stays running ---
;; "done" gets a thinking + completion (the turn ends); "running" gets only a
;; thinking-chunk (the turn stays :running, so a steer can queue into it).
(reset! chat/call-seam
        (fn [chat-id text]
          (if (= chat-id "running")
            [{:v 1 :kind "thinking-chunk" :text "still thinking"}]
            [{:v 1 :kind "thinking-chunk" :text "pondering"}
             {:v 1 :kind "completion" :text (str "echo: " text)}])))

;; -- a message round-trips through the handler ---------------------------------
(check "/chat with the csrf -> 204" 204
       (:status (handler/handler {:uri "/chat" :query-string "chat-id=done&text=hello"
                                  :headers host})))
(let [c (get-in @board/board [:chats :chats "done"])]
  (check "the transcript round-trips, the thought carried onto the answer"
         [{:role :user :content "hello"}
          {:role :assistant :content "echo: hello" :thinking "pondering"}]
         (:messages c))
  (check "the completion ended the turn" :done (:turn c)))

;; -- steering queues into a running turn, and is a no-op off a finished one ----
(check "/chat (running chat) -> 204" 204
       (:status (handler/handler {:uri "/chat" :query-string "chat-id=running&text=hi"
                                  :headers host})))
(check "/chat/steer -> 204" 204
       (:status (handler/handler {:uri "/chat/steer" :query-string "chat-id=running&text=also"
                                  :headers host})))
(let [c (get-in @board/board [:chats :chats "running"])]
  (check "the steer queued into the running turn" ["also"] (:steered c))
  (check "the turn is still running" :running (:turn c)))

(check "/chat/steer off a finished turn -> 204" 204
       (:status (handler/handler {:uri "/chat/steer" :query-string "chat-id=done&text=late"
                                  :headers host})))
(check "the steer off a finished turn is a no-op" []
       (get-in @board/board [:chats :chats "done" :steered]))

;; -- the SSE render carries the transcript -------------------------------------
(let [r (handler/handler {:jolt.datastar/sse-request true
                          :headers (assoc host "accept" "text/html")
                          :query-string ""})]
  (check "sse render status" 200 (:status r))
  (check-true "the sse render carries the transcript"
              (str/includes? (:body r) "echo: hello")))

;; -- the chats tab renders the store (terminal surface) ------------------------
(check-true "the chats section renders the transcript"
            (str/includes? (pr-str (gv/chats-section @board/board))
                           "echo: hello"))

(println "ALL CHAT HANDLER TESTS PASSED")
