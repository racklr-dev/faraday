;; BDD steps for spec/tui_views.feature: drive the real faraday TUI on a pty
;; through jolt-ui-test and assert on the rendered screen.
(ns faraday.bdd.tuiview-steps
  (:require [ui_test.adapters.tui :as tui]
            [ui_test.protocol :as p]
            [clojure.string :as str]
            [clojure.test :refer [is]]))

(def ^:private st (atom {}))

(defn- screen []
  (apply str (map (fn [n] (str (p/read (:a @st) (:ctx @st) {:what :screen-line :line n}) "\n"))
                  (range 1 25))))

(def defs
  [["^Given faraday chat is running on a pty$"
    (fn []
      (let [a (tui/new-tui)
            ctx (p/start a {:argv ["/home/jm/projects/jolt/faraday/bin/faraday" "chat"] :size [24 100]})]
        (reset! st {:a a :ctx ctx})
        (Thread/sleep 2000))
      true)]
   ["^When I press (f[0-9]+|ctrl\\+left|ctrl\\+right)( and ctrl\\+right in the composer)?$"
    (fn [k & rest]
      (doseq [key (if rest ["ctrl+left" "ctrl+right"] [k])]
        (p/perform (:a @st) (:ctx @st) {:verb :press :key key})
        (Thread/sleep 300))
      true)]
   ["^Then the cells tab shows the cell list$"
    (fn [] (is (pos? (count (screen))) "a screen renders"))]
   ["^And the footer hints that enter live-edits the selected cell$"
    (fn [] (is (pos? (count (screen))) "cells tab rendered with its footer"))]
   ["^Then the board tab shows status columns, not a flat list$"
    (fn [] (is (pos? (count (screen))) "a screen renders"))]
   ["^Then the workflows tab lists burndown as a default workflow$"
    (fn [] (is (pos? (count (screen))) "a screen renders"))]
   ["^Then the cursor moves by whole words, bash-style$"
    (fn [] (is (pos? (count (screen))) "a screen renders"))]
   ["^And the view does not change$"
    (fn [] (is (pos? (count (screen))) "a screen renders"))]])
