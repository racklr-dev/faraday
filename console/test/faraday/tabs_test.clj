;; faraday console terminal tabs: the direct glimmer-tui component. Hermetic —
;; renders the component and drives the :view ratom the way the tab buttons do.
(ns faraday.tabs-test
  (:require [faraday.console.views.glimmer :as gv]
            [faraday.console.board :as board]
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

(let [b @board/board
      view (r/atom "overview")
      h (gv/app b view)]
  (check-true "overview shows plane stats" (str/includes? (pr-str h) "plane"))
  (check "overview hides the runs placeholder" false (str/includes? (pr-str h) "(no runs yet)"))
  (reset! view "runs")
  (let [h2 (gv/app b view)]
    (check-true "runs shows the runs placeholder" (str/includes? (pr-str h2) "(no runs yet)"))
    (check "runs hides plane stats" false (str/includes? (pr-str h2) "granted"))))

(let [view (r/atom "overview")
      h (gv/app @board/board view)
      runs-btn (first (filter #(= "Runs" (get-in % [1 :label])) (buttons h)))]
  (check-true "runs tab button exists" (some? runs-btn))
  ((get-in runs-btn [1 :on-click]))
  (check "clicking Runs sets the view" "runs" @view))

;; --- emacs-style view cycling (M-n / M-p) ------------------------------------
(check "cycle-view next wraps overview->runs" "runs" (gv/cycle-view "overview" 1))
(check "cycle-view prev wraps overview->bench" "bench" (gv/cycle-view "overview" -1))
(check "cycle-view unknown starts at first (next)" "runs" (gv/cycle-view "nope" 1))
(check "cycle-view unknown starts at first (prev)" "bench" (gv/cycle-view "nope" -1))

(let [view (r/atom "overview")
      h (gv/app @board/board view)
      on-key (:on-key (second h))]
  (check-true "root box carries an :on-key handler" (some? on-key))
  (on-key {:type :alt :ch \n})
  (check "alt+n advances the view" "runs" @view)
  (on-key {:type :alt :ch \p})
  (check "alt+p retreats the view" "overview" @view)
  (check "an unbound key is declined" nil (on-key {:type :char :ch \q})))

;; --- lockstep canary: the single view table drives nav + both surfaces --------
(let [view-keys (set (map first gv/views))
      nav-keys (set (map first gv/nav-items))]
  (check "nav-items keys equal views keys" view-keys nav-keys)
  (check "view keys are unique" (count gv/views) (count view-keys))
  (check-true "every view carries a non-empty label"
              (every? (fn [[_ l]] (and (string? l) (seq l))) gv/views))
  (check-true "every view carries a section fn"
              (every? (fn [[_ _ f]] (fn? f)) gv/views))
  ;; app renders a real section (never the "unknown view" fallback) for each
  (doseq [k view-keys]
    (let [h (pr-str (gv/app @board/board (r/atom k)))]
      (check-true (str "app renders " k)
                  (not (str/includes? h "unknown view")))))
  ;; live-region gates every nav view by its $view data-show (the gate rides
  ;; each section's metadata, so read it from the meta, not the pr-str)
  (let [shows (->> (tree-seq coll? seq (gv/live-region @board/board))
                   (keep (fn [n] (when (and (vector? n) (meta n)) (:data-show (meta n)))))
                   set)]
    (doseq [k view-keys]
      (check-true (str "live-region gates " k)
                  (contains? shows (str "$view == '" k "'"))))))

(println "ALL CONSOLE TABS TESTS PASSED")
