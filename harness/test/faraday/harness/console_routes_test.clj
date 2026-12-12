;; faraday.harness.console-routes-test — pin M2 (nc-2859): the typed route
;; table over the seven console tabs. Every route page maps to a view the tab bar
;; renders; the table is exactly the seven tabs in nav order; a deep link, the
;; route memory, and the default all resolve to a typed entry; a removed tab is
;; never resurrected. The handler-level proof (the tab bar renders from the
;; table, a deep link seeds the page's $view) is
;; console/test/faraday/{tabs,handler}_test.clj.
(ns faraday.harness.console-routes-test
  (:require [clojure.test :refer [deftest is]]
            [faraday.board.routes :as br]
            [faraday.board.views.glimmer :as gv]))

(deftest every-route-page-maps-to-a-view
  (is (= [:chats :runs :sandboxes :cells :workflows :board :settings]
         (mapv :page br/routes))
      "the route table is exactly the seven console tabs")
  (is (= (set (map name (map :page br/routes)))
         (set (map first gv/views)))
      "every route page maps to a view the tab bar renders")
  (is (= (set (map first gv/views))
         (set (map first gv/nav-items)))
      "nav items and views share the route table's keys"))

(deftest deep-link-restores-its-tab
  (is (= :settings (:page (br/deep-link {:page :chats} "/settings")))
      "the deep link wins over the remembered tab")
  (is (= :runs (:page (br/deep-link {:page :runs} nil)))
      "with no link the remembered tab restores")
  (is (= :board (:page (br/deep-link nil nil)))
      "with neither, the default tab restores")
  (is (= :board (:page (br/deep-link {:page :removed-tab} "nosuchtab")))
      "a removed tab and an unknown link fall through to the default"))

(let [s (clojure.test/run-tests 'faraday.harness.console-routes-test)]
  (when-not (zero? (+ (:fail s) (:error s))) (System/exit 1)))
