;; faraday.console-export-spec — the writ spec for M6's pure core: the
;; portability leaf (faraday.board.export). A session bundle carries one
;; session's durable identity — id, title, transcript — in a versioned
;; envelope, and re-import hands that session back; a world checkpoint carries
;; the durable board state — the chat and composer stores — and restore hands
;; the world back. Every function is total on any input (a stray chat bundles
;; with no session, a stray board checkpoints an empty world, and a bundle or
;; checkpoint that is not one of ours re-imports to nil). The console only
;; adapts Ring requests onto this (faraday.console.export); the bundle is
;; derived from the board ratom, never stored.
(ns faraday.console-export-spec
  (:require [faraday.board.export :as ex]
            [writ.spec :refer [spec ann law refine graph]]))

(spec faraday.board.export {:require :tested})

(ann session-bundle [Any -> Any])
(ann re-import [Any -> Any])
(ann world-checkpoint [Any -> Any])
(ann restore-checkpoint [Any -> Any])

(refine Bundle [m Any] (map? m))

(graph session-bundle {})

;; ---- the session bundle ------------------------------------------------------------

;; a well-formed chat bundles into a versioned session envelope
(law session-bundle-carries-the-envelope
  (let [b (ex/session-bundle {:id "c1" :title "first" :messages [{:role :user :content "hi"}]})]
    (and (= "faraday.session" (:format b))
         (= 1 (:version b)))))

;; the bundle carries the session's durable identity and transcript
(law session-bundle-carries-the-durable-session
  (let [b (ex/session-bundle {:id "c1" :title "first" :messages [{:role :user :content "hi"}]
                              :turn :done :steered []})]
    (= {:id "c1" :title "first" :messages [{:role :user :content "hi"}]}
       (:session b))))

;; a stray chat bundles with no session but a well-formed envelope
(law session-bundle-is-total-on-stray-input
  (let [b (ex/session-bundle 42)]
    (and (= "faraday.session" (:format b))
         (= 1 (:version b))
         (nil? (:session b)))))

;; ---- re-import ---------------------------------------------------------------------

;; re-import hands back the session the bundle carries
(law re-import-returns-the-carried-session
  (let [chat {:id "c1" :title "first" :messages [{:role :user :content "hi"}]}]
    (= chat (ex/re-import (ex/session-bundle chat)))))

;; the round-trip is stable: re-exporting a re-imported session reproduces the bundle
(law re-import-round-trip-is-stable
  (let [chat {:id "c1" :title "first" :messages [{:role :user :content "hi"}]}
        b (ex/session-bundle chat)]
    (= b (ex/session-bundle (ex/re-import b)))))

;; re-import is total on stray input: nil, a non-map, a string
(law re-import-is-total-on-stray-input
  (and (nil? (ex/re-import nil))
       (nil? (ex/re-import 42))
       (nil? (ex/re-import "stray"))))

;; a bundle whose format is not a session bundle re-imports to nil
(law re-import-of-a-foreign-format-is-nil
  (nil? (ex/re-import {:format "faraday.world-checkpoint" :version 1 :world {}})))

;; a bundle of a version this reader does not know re-imports to nil
(law re-import-of-an-unknown-version-is-nil
  (nil? (ex/re-import {:format "faraday.session" :version 2 :session {:id "c1"}})))

;; ---- the world checkpoint ----------------------------------------------------------

;; a board checkpoints into a versioned world envelope carrying the durable stores
(law world-checkpoint-carries-the-durable-world
  (let [cp (ex/world-checkpoint {:chats {:chats {"c1" {:id "c1"}}}
                                 :composer {:composers {}}
                                 :runs [{:agent "alice"}]})]
    (and (= "faraday.world-checkpoint" (:format cp))
         (= 1 (:version cp))
         (= {:chats {:chats {"c1" {:id "c1"}}} :composer {:composers {}}}
            (:world cp)))))

;; a stray board checkpoints an empty world but a well-formed envelope
(law world-checkpoint-is-total-on-stray-input
  (let [cp (ex/world-checkpoint 42)]
    (and (= "faraday.world-checkpoint" (:format cp))
         (nil? (:world cp)))))

;; restore hands back the world the checkpoint carries
(law restore-checkpoint-returns-the-carried-world
  (let [cp (ex/world-checkpoint {:chats {:chats {}} :composer {:composers {}}})]
    (= {:chats {:chats {}} :composer {:composers {}}}
       (ex/restore-checkpoint cp))))

;; restore is total on stray input: nil, a non-map
(law restore-checkpoint-is-total-on-stray-input
  (and (nil? (ex/restore-checkpoint nil))
       (nil? (ex/restore-checkpoint 42))))

;; a session bundle is not a world checkpoint: restore re-imports it to nil
(law restore-of-a-session-bundle-is-nil
  (nil? (ex/restore-checkpoint (ex/session-bundle {:id "c1"}))))
