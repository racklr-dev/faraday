;; faraday console composer handler test (M4, nc-BD41): the composer state
;; machine is handler-tested. Hermetic - no KVM, no server, no model: the
;; handler, the board ratom's composer store, and a seeded session. Proves the
;; door guards the composer routes (CSRF), a draft round-trips, an attachment
;; rides the composer, a tool approval surfaces with the draft and the
;; attachments riding through untouched (system-side, through the board
;; mutator), approve/deny settle it, and the render carries the approval.
(ns faraday.composer-test
  (:require [faraday.console.handler :as handler]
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

;; -- the door: composer routes are state-changing, so they are protected -------
(reset! handler/session-atom nil)
(check "no session -> /composer/draft 403" 403
       (:status (handler/handler {:uri "/composer/draft" :headers {"host" "127.0.0.1"}})))

(def session (bs/seed-session "m4-composer-test"))
(def csrf (:csrf-token session))
(def host {"host" "127.0.0.1" "x-csrf-token" csrf})
(reset! handler/session-atom session)

(check "/composer/draft without the csrf token -> 403" 403
       (:status (handler/handler {:uri "/composer/draft" :query-string "chat-id=c1&text=x"
                                  :headers {"host" "127.0.0.1"}})))

;; -- a draft round-trips through the handler ------------------------------------
(check "/composer/draft with the csrf -> 204" 204
       (:status (handler/handler {:uri "/composer/draft"
                                  :query-string "chat-id=c1&text=draft%20text"
                                  :headers host})))
(check "the draft round-trips" "draft text"
       (get-in @board/board [:composer :composers "c1" :draft]))

;; -- an attachment rides the composer --------------------------------------------
(check "/composer/attach -> 204" 204
       (:status (handler/handler {:uri "/composer/attach"
                                  :query-string "chat-id=c1&kind=file&path=notes.md"
                                  :headers host})))
(check "the attachment rides the composer" [{:kind :file :path "notes.md"}]
       (get-in @board/board [:composer :composers "c1" :attachments]))

;; -- a tool approval surfaces (system-side), with the draft and the attachments
;;    riding through untouched -----------------------------------------------------
(board/composer-request-approval! "c1" {:tool "run_shell" :args {:argv ["rm" "-rf" "/"]}})
(let [comp (get-in @board/board [:composer :composers "c1"])]
  (check "the approval surfaces pending"
         {:tool "run_shell" :args {:argv ["rm" "-rf" "/"]} :status :pending}
         (:approval comp))
  (check "the draft rides through the approval" "draft text" (:draft comp))
  (check "the attachments ride through the approval"
         [{:kind :file :path "notes.md"}] (:attachments comp)))

;; -- the render carries the approval (the chat exists, so the frame draws) -------
(board/chat-send! "c1" "hi")
(check-true "the chats section carries the approval"
            (str/includes? (pr-str (gv/chats-section @board/board)) "run_shell"))
(let [r (handler/handler {:jolt.datastar/sse-request true
                          :headers (assoc host "accept" "text/html")
                          :query-string ""})]
  (check "sse render status" 200 (:status r))
  (check-true "the sse render carries the approval"
              (str/includes? (:body r) "run_shell")))

;; -- approve settles it -------------------------------------------------------------
(check "/composer/approve -> 204" 204
       (:status (handler/handler {:uri "/composer/approve"
                                  :query-string "chat-id=c1"
                                  :headers host})))
(check "the approval is approved" :approved
       (get-in @board/board [:composer :composers "c1" :approval :status]))

;; -- deny settles a later request ----------------------------------------------------
(board/composer-request-approval! "c1" {:tool "write_file" :args {:path "x"}})
(check "/composer/approve verdict=denied -> 204" 204
       (:status (handler/handler {:uri "/composer/approve"
                                  :query-string "chat-id=c1&verdict=denied"
                                  :headers host})))
(check "the approval is denied" :denied
       (get-in @board/board [:composer :composers "c1" :approval :status]))

(println "ALL COMPOSER HANDLER TESTS PASSED")
