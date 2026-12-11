;; faraday.console.routes — the console's ring adapter over the typed route
;; table. The board leaf (faraday.board.routes) is pure data-and-functions, so
;; writ can prove it and the BDD runner (harness classpath, no faraday.console
;; after M0) can pin it; this ns is the only place that knows a request is a Ring
;; map with :uri / :query-string, lifting the route off and delegating. The
;; handler seeds the page's $view signal from it, so a deep link restores its
;; tab on load.
(ns faraday.console.routes
  (:require [clojure.string :as str]
            [faraday.board.routes :as br]))

(defn- parse-query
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

(defn uri-route
  "The typed route the request's path names, or nil: GET /chats resolves to the
  chats entry, GET / and unknown paths to nil. Pure delegation to the board
  table — this adapter adds no routing policy of its own."
  [req]
  (br/resolve-route (:uri req)))

(defn tab-route?
  "True when the request's path is one of the table's tab paths — a deep link
  that should restore its tab rather than fall through to the page root."
  [req]
  (boolean (uri-route req)))

(defn dispatch-uri
  "The uri the handler dispatches on: a tab path folds to \"/\" (the page
  branch), everything else passes through untouched. Lets the handler serve
  deep links without a case branch per tab — the page branch then seeds the
  resolved view via initial-view."
  [req]
  (if (tab-route? req) "/" (:uri req)))

(defn initial-view
  "The view key to seed the console page with: the deep-linked tab (path or
  ?page=/?view= query), failing that the default page. The handler seeds this
  into the page's $view signal, so a deep link restores its tab on load and a
  bare load lands on the board."
  [req]
  (name (:page (or (uri-route req)
                   (let [q (parse-query (:query-string req))]
                     (or (br/resolve-route (:page q))
                         (br/resolve-route (:view q))))
                   (br/resolve-route br/default-page)))))
