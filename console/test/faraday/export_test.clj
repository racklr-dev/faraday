;; faraday console export handler test (M6, nc-C407): the portability seams are
;; handler-tested against the board's live model. Hermetic - no KVM, no server,
;; no model: the handler and the board ratom seeded with a chat, and the
;; export bundle read back through the handler's own body is re-imported by
;; the leaf - the acceptance: an export action returns a bundle the tests can
;; re-import. Proves the door still guards the reads (no session -> 403), a
;; seeded session reads them open without a CSRF token (the CSRF token only
;; guards mutations), each endpoint returns 200 with its EDN bundle, the
;; session bundle re-imports with the transcript intact, the world checkpoint
;; restores, and an unknown /api/ path is a 404.
(ns faraday.export-test
  (:require [faraday.console.handler :as handler]
            [faraday.board :as board]
            [faraday.board.session :as bs]
            [faraday.board.export :as ex]
            [clojure.edn :as edn]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))
(defn check-true [label got] (check label true (boolean got)))

;; -- seed the board with an open session and a seeded session --------------------------
(board/chat-send! "default" "hello world")
(def session (bs/seed-session "m6-export-test"))
(reset! handler/session-atom session)

;; -- the door still guards the reads: no session denies every route -----------------------
(reset! handler/session-atom nil)
(check "/api/export/session with no session -> 403" 403
       (:status (handler/handler {:uri "/api/export/session" :headers {"host" "127.0.0.1"}})))
(check "/api/export/checkpoint with no session -> 403" 403
       (:status (handler/handler {:uri "/api/export/checkpoint" :headers {"host" "127.0.0.1"}})))
(reset! handler/session-atom session)

;; -- reads are open with a session, no CSRF: the token only guards mutations --------------
(def host {"host" "127.0.0.1"})
(check "/api/export/session with a session -> 200" 200
       (:status (handler/handler {:uri "/api/export/session" :headers host})))
(check "/api/export/checkpoint with a session -> 200" 200
       (:status (handler/handler {:uri "/api/export/checkpoint" :headers host})))

;; -- the session bundle re-imports through the handler's own body -------------------------
(let [r (handler/handler {:uri "/api/export/session" :headers host})]
  (check "the session bundle content-type" "application/edn; charset=utf-8"
         (get-in r [:headers "Content-Type"]))
  (let [bundle (edn/read-string (:body r))
        imported (ex/re-import bundle)]
    (check "the bundle re-imports with the chat's identity" "default" (:id imported))
    (check "the bundle re-imports with the transcript intact"
           [{:role :user :content "hello world"}] (:messages imported))))

;; -- the world checkpoint restores the durable stores --------------------------------------
(let [r (handler/handler {:uri "/api/export/checkpoint" :headers host})
      world (ex/restore-checkpoint (edn/read-string (:body r)))]
  (check-true "the checkpoint carries the chat store"
              (get-in world [:chats :chats "default"])))

;; -- an unknown /api/ path is a 404 -----------------------------------------------------------
(check "unknown /api/ path -> 404" 404
       (:status (handler/handler {:uri "/api/nope" :headers host})))

(println "ALL EXPORT HANDLER TESTS PASSED")
