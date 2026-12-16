;; tui_tabs_test — the TUI/console parity pins: the tab bar renders one button
;; per route of the shared board table, and the non-chat views render their
;; lists. Run: jolt run test/faraday/tui_tabs_test.clj from harness/.
(require '[faraday.harness.views :as views]
         '[faraday.board.routes :as br]
         '[clojure.test :refer [is deftest run-tests]]
         '[glimmer-tui.widget :as w])

(defn- hiccup-child?
  "True for a hiccup child worth recursing into: a vector or a list of forms,
  not a map, keyword, string or number."
  [x]
  (and (or (vector? x) (seq? x)) (not (map? x)) (not (keyword? x)) (not (string? x)) (not (number? x))))

(defn- collect-tag
  "Every hiccup form in a tree whose tag is `tag`."
  [tag h]
  (when (or (vector? h) (seq? h))
    (concat (when (= tag (first h)) [h])
            (when (seq h)
              (mapcat #(collect-tag tag %) (filter hiccup-child? (if (vector? h) (rest h) h)))))))

(deftest tab-bar-mirrors-the-route-table
  (let [bs (collect-tag :button (views/tab-bar {:view :chats :on-select identity}))]
    (is (= (count br/routes) (count bs))
        "one button per route, so the TUI tab set equals the console's")
    (is (every? (fn [r] (some (fn [b] (let [l (:label (second b))]
                                        (or (= l (str (:label r)))
                                            (= l (str "▸ " (:label r))))))
                              bs))
                br/routes)
        "every route label appears on the bar")
    (is (some (fn [b] (= "▸ Chats" (:label (second b)))) bs)
        "the active tab is marked")))

(deftest list-view-renders-its-items
  (let [hs (views/list-view {:title "cells" :items ["[1] a" "[2] b"] :footer "f"})
        labels (mapv :label (map second (collect-tag :label hs)))]
    (is (some #(= "cells" %) labels) "title renders")
    (is (some #(.contains ^String % "[1] a") labels) "items render")
    (is (some #(.contains ^String % "f") labels) "footer renders")))

(run-tests)
