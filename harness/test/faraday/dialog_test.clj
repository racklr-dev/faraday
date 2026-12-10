;; faraday.harness.dialog test: the pure navigation math and row formatting.
;; Run: cd harness && jolt run test/faraday/dialog_test.clj
(ns faraday.dialog-test
  (:require [clojure.string :as str]
            [faraday.themes :as themes]
            [faraday.harness.dialog :as dlg]
            [glimmer-tui.keys :as k]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

;; -- filter -------------------------------------------------------------------
(let [items [{:label "model" :value "deepseek-chat"}
             {:label "api-key" :value "sk-hidden" :desc "the key"}
             {:label "temperature" :value "0.4"}]]
  (check "blank filter returns all" 3 (count (dlg/filter-items items "")))
  (check "filter matches label" 1 (count (dlg/filter-items items "model")))
  (check "filter matches value" 1 (count (dlg/filter-items items "hidden")))
  (check "filter matches desc" 1 (count (dlg/filter-items items "key")))
  (check "filter is case-insensitive" 1 (count (dlg/filter-items items "DEEP")))
  (check "no match is empty" 0 (count (dlg/filter-items items "zzz"))))

;; -- step ---------------------------------------------------------------------
(let [items (vec (range 10))]
  (check "down advances" 1 (dlg/step items 0 :down))
  (check "down clamps at end" 9 (dlg/step items 9 :down))
  (check "up clamps at 0" 0 (dlg/step items 0 :up))
  (check "page-down jumps 8" 8 (dlg/step items 0 :page-down))
  (check "page-up clamps" 0 (dlg/step items 3 :page-up))
  (check "home is 0" 0 (dlg/step items 7 :home))
  (check "end is last" 9 (dlg/step items 2 :end))
  (check "empty list steps to 0" 0 (dlg/step [] 0 :down)))

;; -- toggle / fold / tab ------------------------------------------------------
(let [items [{:label "a" :kind :toggle :checked? false}
             {:label "b" :kind :row}]]
  (check "toggle flips on" true (get-in (dlg/toggle-at items 0) [0 :checked?]))
  (check "toggle flips off" false (get-in (dlg/toggle-at (dlg/toggle-at items 0) 0) [0 :checked?]))
  (check "toggle out of range is a no-op" items (dlg/toggle-at items 9)))

(let [items [{:label "p" :children [{:label "c"}] :expanded? false}]]
  (check "fold right unfolds" true (get-in (dlg/fold-at items 0 :right) [0 :expanded?]))
  (check "fold left folds" false (get-in (dlg/fold-at items 0 :left) [0 :expanded?])))

(check "tab advances" 1 (dlg/step-tab 3 0 :tab))
(check "tab clamps" 2 (dlg/step-tab 3 2 :tab))
(check "shift-tab clamps at 0" 0 (dlg/step-tab 3 0 :shift-tab))

;; -- row formatting -----------------------------------------------------------
(let [row (dlg/format-row {:label "model" :value "deepseek"} 10)]
  (check "format-row pads name to a column" "model       deepseek" row))
(check "format-row drops value when absent" "model"
       (dlg/format-row {:label "model"} 10))
(check "toggle row shows an unchecked box" "[ ] quiet"
       (dlg/format-row {:label "quiet" :kind :toggle :checked? false} 0))
(check "toggle row shows a checked box" "[x] quiet"
       (dlg/format-row {:label "quiet" :kind :toggle :checked? true} 0))
(check "tree row shows a fold marker" "▸ parent"
       (dlg/format-row {:label "parent" :children [{}] :expanded? false} 0))
(check "tree depth indents two spaces" "  child"
       (dlg/format-row {:label "child" :depth 1} 0))
(check "desc is appended after the value"
       (str (dlg/format-row {:label "model" :value "deepseek"} 10) "  the model")
       (dlg/format-row {:label "model" :value "deepseek" :desc "the model"} 10))

;; -- key mapping --------------------------------------------------------------
(check "up maps to a step" [:step :up] (dlg/key-action (k/decode 259) false))
(check "pgdn maps to page-down" [:step :page-down] (dlg/key-action (k/decode 338) false))
(check "space toggles" [:toggle] (dlg/key-action (k/decode 32) false))
(check "right folds" [:fold :right] (dlg/key-action (k/decode 261) false))
(check "enter activates" [:activate] (dlg/key-action (k/decode 10) false))
(check "tab with no tabs declines" nil (dlg/key-action (k/decode 9) false))
(check "tab with tabs switches" [:tab :tab] (dlg/key-action (k/decode 9) true))
(check "a letter filters" [:filter-char \h] (dlg/key-action (k/decode 104) false))
(check "ctrl+y is declined" nil (dlg/key-action (k/decode 25) false))
  (check "esc maps to an escape action" [:escape] (dlg/key-action (k/decode 27) false))

;; -- staged Esc: precise restore (Phase 2 #1) ---------------------------------
;; Esc backs out one layer at a time: a filter query stands, so the first Esc
;; clears it; only once the query is empty does the next Esc close. The decision
;; is pure (escape-outcome) so the shell just wires it.
(check "a standing query means Esc clears"
       [:clear] (dlg/escape-outcome {:items [] :selected 0 :filter "ab"}))
(check "an empty query means Esc closes"
       [:close] (dlg/escape-outcome {:items [] :selected 0 :filter ""}))
(check "a whitespace-only query still counts as standing"
       [:clear] (dlg/escape-outcome {:items [] :selected 0 :filter " "}))
(check "a dialog with no filter key counts as empty"
       [:close] (dlg/escape-outcome {:items [] :selected 0}))
(let [dlg {:items [{:label "a"} {:label "b"}] :selected 2 :filter "qu"}]
  (let [cleared (dlg/apply-action dlg [:escape])]
    (check "apply-action escape clears the query" "" (:filter cleared))
    (check "apply-action escape resets the selection" 0 (:selected cleared))))
(check "apply-action escape on an empty query is a no-op reset"
       {:items [{:label "a"}] :selected 0 :filter ""}
       (dlg/apply-action {:items [{:label "a"}] :selected 0 :filter ""} [:escape]))

;; -- confirm dialog (Phase 2 #1): the menu system's safety primitive ----------
;; A :confirm dialog poses a question over two fixed rows (confirm / cancel);
;; the shell fires its own callback when :activate lands on the confirm row.
(let [dlg (dlg/confirm-state "delete everything?")]
  (check "confirm dialog is a :confirm kind" :confirm (:kind dlg))
  (check "confirm dialog carries its message" "delete everything?" (:message dlg))
  (check "confirm dialog has two fixed rows" 2 (count (:items dlg)))
  (check "confirm dialog starts on the confirm row" 0 (:selected dlg))
  (check "the first row confirms" :confirm (get-in dlg [:items 0 :id]))
  (check "the second row cancels" :cancel (get-in dlg [:items 1 :id]))
  (check "a confirm dialog is not filterable away" dlg
         (dlg/apply-action dlg [:filter-char \x])))
(check "confirm-choice reads the selected row"
       :confirm (dlg/confirm-choice (dlg/confirm-state "sure?")))
(check "confirm-choice reads cancel after stepping down"
       :cancel (dlg/confirm-choice (dlg/apply-action (dlg/confirm-state "sure?") [:step :down])))

;; -- apply-action -------------------------------------------------------------
(let [dlg {:items [{:label "a"} {:label "b"} {:label "c"}] :selected 1 :filter ""}]
  (check "step down moves selection" 2 (:selected (dlg/apply-action dlg [:step :down])))
  (check "filter char appends and resets" ["x" 0]
         [(:filter (dlg/apply-action dlg [:filter-char \x]))
          (:selected (dlg/apply-action dlg [:filter-char \x]))])
  (check "filter backspace drops last" "a"
         (:filter (dlg/apply-action (assoc dlg :filter "ab") [:filter-backspace])))
  (check "activate leaves the model unchanged" dlg (dlg/apply-action dlg [:activate])))

;; -- wrapped rows -------------------------------------------------------------
(let [sp15 (apply str (repeat 15 " "))
      rows (dlg/format-rows
            [{:label "model" :value "deepseek-chat"}
             {:label "system-prompt"
              :value "You are faraday, a terminal work agent that carries out orders end to end with tools, then answers with what was done and verified."}
             {:label "note"
              :desc "a very long description that should wrap onto a second line and then be clipped with an ellipsis because it keeps going past the available column width of the dialog"}]
            64)
      lines (fn [r] (vec (str/split (:label r) #"\n" -1)))]
  (check "short value stays on one line" 1 (count (lines (first rows))))
  (check "long value wraps to two lines" 2 (count (lines (second rows))))
  (check "long desc wraps and clips to two lines" 2 (count (lines (last rows))))
  (check "clipped value ends with an ellipsis" true (str/ends-with? (:label (second rows)) "…"))
  (check "clipped desc ends with an ellipsis" true (str/ends-with? (:label (last rows)) "…"))
  (check "continuation lines hang-indent under the value column"
         true
         (str/starts-with? (second (lines (second rows))) sp15))
  (check "wrapped rows stay inside the dialog content width"
         true
         (every? #(<= (count %) 56) (mapcat lines rows))))

;; -- confirm dialog view: the question renders over the two fixed rows -------
;; dialog-view is pure hiccup and every text rides a :label attr, so we collect
;; those. Themes are bound hermetically; labels do not depend on the palette.
(defn- hiccup-labels [x acc]
  (cond
    (nil? x) acc
    (string? x) acc
    (map? x) (if-let [l (:label x)] (conj acc l) acc)
    (seq? x) (reduce hiccup-labels acc x)
    (vector? x) (reduce hiccup-labels acc x)
    :else acc))
(let [sf (doto (java.io.File/createTempFile "dlg-view" ".json") (spit "{}"))]
  (binding [themes/*settings-file* sf
            themes/*system-appearance* :dark]
    (let [st (assoc (dlg/confirm-state "delete everything?")
                    :title "Confirm"
                    :on-key (constantly false)
                    :on-close (constantly nil))
          labels (hiccup-labels (dlg/dialog-view st) [])]
      (check "the confirm view renders its message" true
             (some #(str/includes? % "delete everything?") labels))
      (check "the confirm view renders the confirm row" true
             (some #(str/includes? % "confirm") labels))
      (check "the confirm view renders the cancel row" true
             (some #(str/includes? % "cancel") labels)))))

;; -- swatch rows: a row carrying :swatches paints its colours inline --------
(defn- hiccup-attrs [k x acc]
  (cond
    (nil? x) acc
    (string? x) acc
    (map? x) (if-let [v (k x)] (conj acc v) acc)
    (sequential? x) (reduce (fn [a e] (hiccup-attrs k e a)) acc x)
    :else acc))
(let [sf (doto (java.io.File/createTempFile "dlg-swatch" ".json") (spit "{}"))]
  (binding [themes/*settings-file* sf
            themes/*system-appearance* :dark]
    (let [st {:title "themes"
              :items [{:label "tungsten"
                       :swatches [[:canvas "#112233"] [:user "#fb923c"]]}]
              :selected 0 :filter "" :filter? false
              :on-key (constantly false) :on-close (constantly nil)}
          bgs (hiccup-attrs :bg (dlg/dialog-view st) [])]
      (check "a swatch row paints its canvas swatch" true (boolean (some #{"#112233"} bgs)))
      (check "a swatch row paints its user swatch" true (boolean (some #{"#fb923c"} bgs))))))

(println "ALL DIALOG TESTS PASSED")
