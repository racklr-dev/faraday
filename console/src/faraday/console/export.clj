;; faraday.console.export - the console's export adapter: the portability seams
;; served as EDN read endpoints - /api/export/session bundles the session the
;; query names (:chat-id, default "default"), /api/export/checkpoint checkpoints
;; the world - both shaped by the board leaf (faraday.board.export) off the
;; board ratom. The paths sit under /api/ so they never collide with the tab
;; paths. Reads are open on loopback (the Host door still guards them, like the
;; other reads), and each returns 200 with the bundle as EDN: a native glimmer
;; client decodes it directly and re-imports it through the leaf, no SSE tick
;; required.
(ns faraday.console.export
  (:require [clojure.string :as str]
            [faraday.board :as board]
            [faraday.board.chat :as chat]
            [faraday.board.export :as ex]))

(defn- query-params
  "Decode a ring query-string into a keyword-keyed map, URL-decoding values.
  Blank or malformed pairs degrade to empty strings rather than throwing."
  [qs]
  (if (str/blank? qs)
    {}
    (into {}
      (for [kv (str/split qs #"&")]
        (let [[k v] (str/split kv #"=" 2)]
          [(keyword (try (java.net.URLDecoder/decode (or k "") "UTF-8")
                         (catch Exception _ (or k ""))))
           (try (java.net.URLDecoder/decode (or v "") "UTF-8")
                (catch Exception _ (or v "")))])))))

(defn bundle
  "The EDN body the request's path reads: the session bundle for the chat the
  query names at /api/export/session, the world checkpoint at
  /api/export/checkpoint, and nil for any other path. The leaf shapes both off
  the board ratom, so the bundle is derived, never stored."
  [uri req]
  (let [b @board/board]
    (case uri
      "/api/export/session"
      (let [q (query-params (:query-string req))
            store (:chats b)
            chat (chat/chat store (or (:chat-id q) "default"))]
        (pr-str (ex/session-bundle chat)))
      "/api/export/checkpoint"
      (pr-str (ex/world-checkpoint b))
      nil)))

(defn respond
  "The Ring response a read endpoint returns: the EDN bundle under an
  application/edn content type (the handler layers :status 200 on it)."
  [body]
  {:headers {"Content-Type" "application/edn; charset=utf-8"}
   :body body})
