;; faraday console terminal tabs: the direct glimmer-tui component. Hermetic —
;; renders the component and drives the :view ratom the way the tab buttons do.
;; M2 (nc-2859): navigation is the typed route table (faraday.board.routes) —
;; the tab bar renders from it, every route page maps to a view, and a fresh
;; console lands on the default page. The lockstep canary pins route pages ==
;; view keys == sections, so the browser tab bar and the terminal nav cannot
;; drift.
(ns faraday.tabs-test
  (:require [faraday.board.views.glimmer :as gv]
            [faraday.board.routes :as br]
            [faraday.board :as board]
            [glimmer.ratom :as r]
            [clojure.string :as str]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))
(defn check-true [label got] (check label true got))

(defn buttons [hiccup]
  (filter #(and (vector? %) (= :button (first %)))
          (tree-seq coll? seq hiccup)))

;; -- the route table is the single source: pages, nav order, default ----------
(check "the route table carries the seven tabs"
       [:chats :runs :sandboxes :cells :workflows :board :settings]
       (mapv :page br/routes))
(check "every route path is unique" 7 (count (set (map :path br/routes))))
(check "the default page is in the table" true (boolean (br/resolve-route br/default-page)))

;; -- every route page maps to a view, and the tab bar renders from the table --
(let [view-keys (set (map first gv/views))
      nav-keys  (set (map first gv/nav-items))
      pages     (set (map name (map :page br/routes)))]
  (check "nav-items keys equal views keys" view-keys nav-keys)
  (check "view keys equal the route pages" pages view-keys)
  (check "view keys are unique" (count gv/views) (count view-keys))
  (check-true "every view carries a non-empty label"
              (every? (fn [[_ l]] (and (string? l) (seq l))) gv/views))
  (check-true "every view carries a section fn"
              (every? (fn [[_ _ f]] (fn? f)) gv/views)))

;; -- the board tab shows the control-plane dashboard ----------------------------
(let [b @board/board
      view (r/atom "board")
      h (gv/app b view)]
  (check-true "board shows plane stats" (str/includes? (pr-str h) "plane"))
  (check-true "board shows gate decisions" (str/includes? (pr-str h) "gate decisions")))

;; -- the runs tab shows the runs placeholder ------------------------------------
(let [b @board/board
      view (r/atom "runs")
      h2 (gv/app b view)]
  (check-true "runs shows the runs placeholder" (str/includes? (pr-str h2) "(no runs yet)"))
  (check "runs hides plane stats" false (str/includes? (pr-str h2) "granted")))

;; -- the tab bar renders one button per route tab; clicking switches views -----
(let [view (r/atom "board")
      h (gv/app @board/board view)
      btns (buttons h)]
  (check "the tab bar renders one button per route tab" (count br/routes) (count btns))
  (let [runs-btn (first (filter #(= "Runs" (get-in % [1 :label])) btns))]
    (check-true "runs tab button exists" (some? runs-btn))
    ((get-in runs-btn [1 :on-click]))
    (check "clicking Runs sets the view" "runs" @view))

;; -- emacs-style view cycling over the route tabs -------------------------------
(check "cycle-view next wraps chats->runs" "runs" (gv/cycle-view "chats" 1))
(check "cycle-view prev wraps chats->settings" "settings" (gv/cycle-view "chats" -1))
(check "cycle-view unknown starts at first (next)" "runs" (gv/cycle-view "nope" 1))
(check "cycle-view unknown starts at first (prev)" "settings" (gv/cycle-view "nope" -1))

;; -- alt+n / alt+p cycle the active view ----------------------------------------
(let [view (r/atom "chats")
      h (gv/app @board/board view)
      on-key (:on-key (second h))]
  (check-true "root box carries an :on-key handler" (some? on-key))
  (on-key {:type :alt :ch \n})
  (check "alt+n advances the view" "runs" @view)
  (on-key {:type :alt :ch \p})
  (check "alt+p retreats the view" "chats" @view)
  (check "an unbound key is declined" nil (on-key {:type :char :ch \q})))

;; -- a fresh console renders the default tab, never the fallback ---------------
(doseq [k (map name (map :page br/routes))]
  (let [h (pr-str (gv/app @board/board (r/atom k)))]
    (check-true (str "app renders " k)
                (not (str/includes? h "unknown view")))))

;; -- live-region gates every nav view by its $view data-show ------------------
(let [shows (->> (tree-seq coll? seq (gv/live-region @board/board))
                 (keep (fn [n] (when (and (vector? n) (meta n)) (:data-show (meta n)))))
                 set)]
  (doseq [k (map first gv/views)]
    (check-true (str "live-region gates " k)
                (contains? shows (str "$view == '" k "'"))))))

(println "ALL CONSOLE TABS TESTS PASSED")
