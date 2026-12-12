;; faraday.console.composer - the console's composer adapter: lift the composer
;; request off a Ring request and drive the board's composer mutators. The
;; board leaf (faraday.board.composer) is pure data-and-functions, so the BDD
;; runner (harness classpath) can pin it; this ns is the only place in the
;; composer path that knows a request is a Ring map with :query-string.
;;
;; The approval request itself is system-side - the turn driver surfaces it
;; through the board's composer-request-approval! (the hermetic handler tests
;; drive it directly) - while the operator's side is the three routes here: the
;; draft, the attachment, and the approve/deny verdict. All three are protected
;; (CSRF) like the chat endpoints, and all return 204: the state rides the board
;; ratom, so wrap-datastar streams the change to the open tabs.
(ns faraday.console.composer
  (:require [clojure.string :as str]
            [faraday.board :as board]))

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

(defn composer-request
  "The composer request a Ring request carries: {:chat-id ...} plus the
  action's own fields - :text for the draft, :kind/:path for the attachment,
  :verdict for the approval. A missing chat-id defaults to \"default\"."
  [req]
  (let [q (query-params (:query-string req))]
    (assoc q :chat-id (or (:chat-id q) "default"))))

(defn set-draft!
  "Set the request's chat's draft to the request's text."
  [req]
  (let [{:keys [chat-id text]} (composer-request req)]
    (board/composer-set-draft! chat-id (or text ""))
    true))

(defn attach!
  "Attach the request's path (kind defaulting to :file) to the request's chat's
  composer: it rides the next prompt."
  [req]
  (let [{:keys [chat-id kind path]} (composer-request req)]
    (board/composer-attach! chat-id (keyword (or kind "file")) (or path ""))
    true))

(defn approve!
  "Settle the request's chat's approval with the request's verdict (defaulting
  to approved): the composer's pending approval takes the verdict's status."
  [req]
  (let [{:keys [chat-id verdict]} (composer-request req)]
    (board/composer-resolve-approval! chat-id (or verdict "approved"))
    true))
