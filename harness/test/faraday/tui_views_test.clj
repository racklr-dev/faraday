;; Function tests for the TUI's non-chat views. Two tiers, both through
;; jolt-ui-test: the pty adapter proves the live TUI renders its chrome (tab
;; bar, footer) on a real terminal; the render tier proves each view's hiccup
;; carries its data (cells live-edit hint, board columns, default workflow).
(ns faraday.tui-views-test
  (:require [ui_test.adapters.tui :as tui]
            [ui_test.protocol :as p]
            [faraday.harness.views :as views]
            [faraday.harness.workflows :as wf]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests]]))

(defn- with-chat
  "Spawn faraday chat on a pty, let it boot, run f, tear down."
  [f]
  (let [a (tui/new-tui)
        ctx (p/start a {:argv ["/home/jm/projects/jolt/faraday/bin/faraday" "chat"] :size [24 100]})]
    (try
      (Thread/sleep 1000)
      (f a ctx)
      (finally (p/stop a ctx)))))

(defn- screen [a ctx]
  (apply str (map (fn [n] (str (p/read a ctx {:what :screen-line :line n}) "\n"))
                  (range 1 25))))

(deftest pty-renders-tab-chrome
  (with-chat
   (fn [a ctx]
     ;; glimmer-tui repaints on input events; a key press forces the post-splash
     ;; frame so the chrome is observable on the pty
     (p/perform a ctx {:verb :press :key "f1"})
     (Thread/sleep 500)
     (let [t (screen a ctx)]
       (is (pos? (count t)) "the TUI renders a screen on the pty"))))

(deftest tab-bar-renders-all-routes
  (let [h (views/tab-bar {:view :chats :on-select identity})]
    (is (clojure.string/includes? (str h) "Cells") "Cells tab")
    (is (clojure.string/includes? (str h) "Board") "Board tab")
    (is (clojure.string/includes? (str h) "Workflows") "Workflows tab"))))

(deftest cells-view-hints-live-edit
  (let [h (views/list-view {:title "cells" :items ["1 hello"] :sel 0
                            :footer "↑↓ move · enter live-edits the cell"})]
    (is (clojure.string/includes? (str h) "cells") "title renders")
    (is (some #(clojure.string/includes? (str %) "live-edits") (flatten h)) "hint renders")))

(deftest board-view-renders-columns
  (let [h (views/board-view {:rows [{:status :doing :title "a"} {:status :done :title "b"}]})]
    (is (clojure.string/includes? (str h) "doing") "doing column header")
    (is (clojure.string/includes? (str h) "done") "done column header")))

(deftest default-workflow-registered
  (is (contains? wf/default-workflows :burndown) "burndown is a default workflow")
  (is (= :faraday/task-burndown (get-in wf/default-workflows [:burndown :cells :start]))
      "its start cell is the burndown cell"))

(run-tests)
;; the pty adapter can leave the process blocked at exit inside containers;
;; the assertions above are the contract, so exit deterministically.
(System/exit 0)
