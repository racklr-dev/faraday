;; faraday.harness.console-export-test — pin M6 (nc-C407): the portability leaf
;; (faraday.board.export). The scenario proof runs on the harness classpath
;; against the pure leaf (where faraday.console does not resolve after M0): a
;; session bundled off the chat store re-imports with its identity and
;; transcript intact, and a world checkpoint restores the durable stores. The
;; handler-level proof (the door, the routes, the bundle re-imported through
;; the handler's own body) is console/test/faraday/export_test.clj (make test).
(ns faraday.harness.console-export-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.board.chat :as chat]
            [faraday.board.export :as ex]))

(deftest bundles-a-session-that-re-imports
  (let [store (-> (chat/new-store)
                  (chat/add-chat "chat-a")
                  (chat/send-message "chat-a" "hello world"))
        bundle (ex/session-bundle (chat/chat store "chat-a"))
        session (ex/re-import bundle)]
    (is (= "chat-a" (:id session))
        "the re-imported session lost its identity")
    (is (= "chat-a" (:title session))
        "the re-imported session lost its title")
    (is (= [{:role :user :content "hello world"}] (:messages session))
        "the re-imported session lost the transcript")))

(deftest checkpoints-the-world-and-restores-it
  (let [world {:chats {:chats {"chat-a" {:id "chat-a"}}}
               :composer {:composers {}}
               :runs [{:agent "alice"}]}
        checkpoint (ex/world-checkpoint world)
        restored (ex/restore-checkpoint checkpoint)]
    (is (= {:chats {:chats {"chat-a" {:id "chat-a"}}}
            :composer {:composers {}}}
           restored)
        "the restored world did not carry the durable stores")
    (is (nil? (ex/re-import checkpoint))
        "a world checkpoint re-imported as a session bundle was not nil")
    (is (nil? (ex/re-import 42))
        "re-import was not total on stray input")))

(let [s (clojure.test/run-tests 'faraday.harness.console-export-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
