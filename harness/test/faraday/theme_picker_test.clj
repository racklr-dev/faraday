;; faraday.harness.theme-picker test: the theme picker's model — its rows (one
;; per available theme, the live one marked) and its preview swatches (the
;; selected theme's key colours for the preview lane). Hermetic: binds a temp
;; themes dir + settings file + appearance, like themes_test.
;; Run: cd harness && jolt run test/faraday/theme_picker_test.clj
(ns faraday.theme-picker-test
  (:require [faraday.themes :as themes]
            [faraday.harness.theme-picker :as tp]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn- tmp-file [suffix content]
  (doto (java.io.File/createTempFile "tp-themes" suffix) (spit content)))

(defn- tmp-dir []
  (doto (java.io.File/createTempFile "tp-dir" ".d") (.delete) (.mkdirs)))

;; -- rows: one per available theme, sorted, the live one marked --------------
(let [d (tmp-dir)]
  (binding [themes/*themes-dir* d
            themes/*settings-file* (tmp-file ".json" "{}")
            themes/*system-appearance* :dark]
    (check "rows lists the built-in tungsten"
           [{:label "tungsten" :id "tungsten" :value nil}]
           (tp/rows nil))
    (check "rows marks the live theme"
           [{:label "tungsten" :id "tungsten" :value "live"}]
           (tp/rows "tungsten"))
    (check "a different current theme marks nothing on tungsten"
           [{:label "tungsten" :id "tungsten" :value nil}]
           (tp/rows "other"))
    ;; a user pack joins the list, sorted by name
    (spit (java.io.File. d "night.toml") "[dark]\nuser = \"#010203\"\n")
    (check "rows include a user theme, sorted by name"
           [{:label "night" :id "night" :value nil}
            {:label "tungsten" :id "tungsten" :value nil}]
           (tp/rows nil))))

;; -- swatches: the selected theme's key colours for the preview lane ---------
(let [d (tmp-dir)]
  (binding [themes/*themes-dir* d
            themes/*settings-file* (tmp-file ".json" "{}")
            themes/*system-appearance* :dark]
    (let [sw (tp/swatches "tungsten")]
      (check "swatches is a vector" true (vector? sw))
      (check "swatches paint the roles in order" tp/swatch-roles (mapv first sw))
      (check "the user swatch is tungsten's dark orange"
             "#fb923c" (second (nth sw 1))))
    (check "swatches of an unknown theme is nil" nil (tp/swatches "nope"))))

(println "ALL THEME-PICKER TESTS PASSED")
(shutdown-agents)
