;; faraday.theme-picker-integration-test — the /theme picker end to end in the
;; mounted chat-app (Phase 2 #4 landing): /theme opens the picker over the real
;; theme foundation, and selecting a row runs themes/select!, switching the live
;; palette + persisting the choice. Hermetic: a temp themes dir (built-in
;; tungsten + a user "night") + a temp settings file, so the operator's real
;; config is never touched. Complements theme_picker_test (the model) and
;; themes_test (select! in isolation) by exercising the actual wiring.
;; Run: cd harness && jolt run test/faraday/theme_picker_integration_test.clj
(ns faraday.theme-picker-integration-test
  (:require [faraday.harness.app :as app]
            [faraday.themes :as themes]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [glimmer.core :as ui]
            [glimmer-tui.core :as tui]
            [glimmer-tui.screen :as scr]
            [glimmer-tui.widget :as w]))

(defn check [label expected got]
  (if (= expected got)
    (println (str "PASS " label))
    (do (println (str "FAIL " label))
        (println (str "  expected " (pr-str expected)))
        (println (str "  got      " (pr-str got)))
        (System/exit 1))))

(defn- screen-text [screen] (apply str (scr/lines screen)))

(defn- tmp-file [suffix content]
  (doto (java.io.File/createTempFile "tpi-" suffix) (spit content)))

(defn- tmp-dir []
  (doto (java.io.File/createTempFile "tpi-dir" ".d") (.delete) (.mkdirs)))

(defn- mount! [screen]
  (let [app (app/chat-app {:call (fn [_] "{:done \"ok\"}")
                            :exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
                            :wrap 40})
        root (w/node :window {})]
    (tui/attach! root screen)
    (ui/mount root :window [app])
    (tui/frame!)
    root))

(let [d (tmp-dir)
      sf (tmp-file ".json" "{\"theme\":\"tungsten\"}")
      _ (spit (java.io.File. d "night.toml") "[dark]\nuser = \"#010203\"\n")
      screen (scr/buffer-screen 60 30)]
  (binding [themes/*themes-dir* d
            themes/*settings-file* sf
            themes/*system-appearance* :dark]
    (mount! screen)
    ;; type /theme and run it -> the picker opens over the theme rows
    (doseq [code [47 116 104 101 109 101]] (tui/press! code) (tui/frame!))
    (tui/press! 10)
    (tui/frame!)
    (let [text (screen-text screen)]
      (check "/theme opens the theme picker" true (str/includes? text "themes"))
      (check "the picker lists the built-in theme" true (str/includes? text "tungsten"))
      (check "the picker lists the user theme" true (str/includes? text "night")))
    ;; rows sort [night tungsten] and the first (night) is selected, so Enter
    ;; activates it -> themes/select! "night"
    (tui/press! 10)
    (tui/frame!)
    (check "selecting the first row switched the live theme" "night" (themes/current))
    (check "the choice persisted to the settings file"
           "night" (:theme (json/read-str (slurp sf) :key-fn keyword)))))

(println "ALL THEME-PICKER INTEGRATION TESTS PASSED")
(shutdown-agents)
