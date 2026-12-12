;; faraday.console.chat - the console's chat adapter: lift the chat request off
;; a Ring request and drive the turn through the board's chat mutators and a
;; call seam. The board leaf (faraday.board.chat) is pure data-and-functions, so
;; the BDD runner (harness classpath) can pin it; this ns is the only place in
;; the chat path that knows a request is a Ring map with :query-string. The call
;; seam is the turn driver the app wires - a fn [chat-id text -> stream-events];
;; the hermetic handler tests install a fake that returns a scripted turn, so the
;; round-trip is proved without a model, and the production app wires the real
;; chat loop (the seam keeps the console free of faraday.harness, M0's edge).
(ns faraday.console.chat
  (:require [clojure.string :as str]
            [faraday.board :as board]))

(defonce call-seam
  "The turn driver: [chat-id text -> stream-events], or nil when none is wired
  (the message is recorded, the turn waits for events). The hermetic handler
  tests install a fake; the app wires the real chat loop."
  (atom nil))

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

(defn chat-request
  "The chat request a Ring request carries: {:chat-id ... :text ...}. A missing
  chat-id defaults to \"default\"; a missing text to \"\"."
  [req]
  (let [q (query-params (:query-string req))]
    {:chat-id (or (:chat-id q) "default")
     :text (or (:text q) "")}))

(defn send!
  "Send the request's message and drive the turn through the call seam: the seam
  is [chat-id text -> stream-events]; each event folds into the board's chat
  store, so wrap-datastar streams the render to the open tabs. With no seam the
  message is recorded and the turn waits."
  [req]
  (let [{:keys [chat-id text]} (chat-request req)]
    (board/chat-send! chat-id text)
    (when-let [f @call-seam]
      (doseq [e (f chat-id text)]
        (board/chat-apply! chat-id e)))
    true))

(defn steer!
  "Steer the request's text into the chat's running turn."
  [req]
  (let [{:keys [chat-id text]} (chat-request req)]
    (board/chat-steer! chat-id text)
    true))
