;; faraday.console-routes-spec — the writ spec for the M2 navigation's pure
;; core: the typed route table (faraday.board.routes). resolve-route maps a page
;; name, path, or deep-link fragment to its typed entry and drops anything the
;; table no longer knows (a removed tab, a typo, empty); parse-route normalizes
;; the sessionStorage shape; remember records the visited page; deep-link lets
;; the link win, then the memory, then the default — always resolving to a typed
;; entry. The console only adapts Ring requests onto this
;; (faraday.console.routes); the tab bar renders from the same table.
(ns faraday.console-routes-spec
  (:require [faraday.board.routes :as br]
            [writ.spec :refer [spec ann law graph refine]]))

(spec faraday.board.routes {:require :tested})

(ann resolve-route [Any -> Any])
(ann parse-route [Any -> Any])
(ann remember [Any -> Any])
(ann deep-link [Any Any -> Any])

(refine RouteEntry [m Any] (map? m))

(graph resolve-route {})

;; the table is exactly the seven tabs, in nav order, each a typed entry
(law the-table-is-the-seven-tabs
  (= [:chats :runs :sandboxes :cells :workflows :board :settings]
     (mapv :page br/routes)))

(law every-entry-carries-a-label-and-a-path
  (every? (fn [e] (and (string? (:label e)) (seq (:label e))
                       (string? (:path e)) (seq (:path e))))
          br/routes))

;; a page name, keyword, path, or deep-link fragment resolves to its typed entry
(law page-name-resolves-to-its-entry
  (= (br/resolve-route "runs") (br/resolve-route "/runs")))

(law keyword-resolves-to-its-entry
  (= :chats (:page (br/resolve-route :chats))))

(law deep-link-fragment-resolves
  (= :settings (:page (br/resolve-route "#/settings"))))

(law unknown-tab-resolves-to-nil
  (nil? (br/resolve-route "nosuchtab")))

(law empty-resolves-to-nil
  (nil? (br/resolve-route "")))

(law blank-resolves-to-nil
  (nil? (br/resolve-route "   ")))

(law page-query-form-resolves
  (= :chats (:page (br/resolve-route "?page=chats"))))

(law bare-page-query-resolves
  (= :chats (:page (br/resolve-route "page=chats"))))

(law nil-resolves-to-nil
  (nil? (br/resolve-route nil)))

;; parse-route normalizes the sessionStorage shape and drops removed tabs
(law parse-route-normalizes-a-stored-map
  (= {:page :runs} (br/parse-route {:page :runs})))

(law parse-route-drops-a-removed-tab
  (nil? (br/parse-route {:page :removed-tab})))

(law parse-route-normalizes-a-bare-string
  (= :cells (:page (br/parse-route "cells"))))

(law parse-route-keeps-id-and-query
  (= {:page :runs :id "run-7" :query "turn=3"}
     (br/parse-route {:page :runs :id "run-7" :query "turn=3"})))

;; remember records the visited page
(law remember-records-the-visited-page
  (= {:page :board} (br/remember {:page :board})))

;; deep-link: the link wins; failing that the memory; failing that the default —
;; always a typed entry, never a resurrected removed tab
(law deep-link-prefers-the-link
  (= :settings (:page (br/deep-link {:page :chats} "/settings"))))

(law deep-link-restores-with-no-memory
  (= :settings (:page (br/deep-link nil "/settings"))))

(law deep-link-falls-back-to-the-memory
  (= :runs (:page (br/deep-link {:page :runs} nil))))

(law deep-link-falls-back-to-the-default
  (= :board (:page (br/deep-link nil nil))))

(law deep-link-never-resurrects-a-removed-tab
  (= :board (:page (br/deep-link {:page :removed-tab} "nosuchtab"))))
