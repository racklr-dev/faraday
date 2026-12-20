;; extracted from faraday.bdd.steps (category split under the
;; module-limit-500-lines epic). Joins steps.clj defs via reduce-into
;; before any-kw widening.
(ns faraday.bdd.consoleops-steps
  (:require [tbd :as g]
            [faraday.bdd.fakes :refer [ctx]]
            [faraday.bdd.support :refer [find-tag mount-tui!]]
            [faraday.harness.app :as app]
            [faraday.board :as cboard]
            [faraday.harness.cli :as cli]
            [faraday.board.views.glimmer :as gv]
            [faraday.harness.pty :as p]
            [faraday.harness.shutdown :as sd]
            [clojure.string :as str]))

(def assert! g/assert!)

(def defs
  [
   ;; ---- console: TUI rendering (headless via glimmer-tui buffer-screen) ----
   [#"^Then the chat surface shows the transcript$"
    (fn []
      (let [component (app/chat-app {:call (fn [_] "")
                                     :exec (fn [_ _] {:status :ok :exit 0 :stdout ""})
                                     :wrap 60})
            tree (mount-tui! component)]
        (assert! (some? (find-tag :scroll tree))
                 "the chat surface rendered no transcript scroll area")))]
   [#"^Then the dashboard shows the board$"
    (fn []
      (let [component (fn [] (gv/app @cboard/board (atom "board")))
            tree (mount-tui! component)]
        (assert! (some? (find-tag :button tree))
                 "the dashboard rendered no board tabs")))]
   ;; ---- pty: headless terminal (primary/secondary pair) ----
   [#"^Then strip-ansi leaves plain text unchanged$"
    (fn [] (assert! (= "hello" (p/strip-ansi "hello")) "strip-ansi changed plain text"))]
   [#"^Then strip-ansi removes a color code$"
    (fn [] (assert! (= "hire" (p/strip-ansi (str "hi" (char 27) "[31m" "re")))
                    "strip-ansi did not remove the color code"))]
   [#"^When a child echoes a marker on the pty$"
    (fn [] (swap! ctx assoc :pty (p/spawn! ["sh" "-c" "echo pty-marker"])) (Thread/sleep 200) true)]
   [#"^Then the primary reads the marker$"
    (fn []
      (let [out (p/read-str (:pty @ctx) 200)]
        (p/close! (:pty @ctx))
        (assert! (str/includes? out "pty-marker") (str "pty output: " (pr-str out)))))]
   ;; ---- gateway: the chat owns only the sampler; clean exit = no leak ----
   [#"^Then stopping every started resource leaks nothing$"
    (fn [] (assert! (empty? (sd/leaked [:sampler] [:sampler])) "a resource leaked on exit"))]
   [#"^Then an unstopped resource is a leak$"
    (fn [] (assert! (= [:gateway] (sd/leaked [:sampler :gateway] [:sampler]))
                    "an unstopped resource did not leak"))]
   ;; ---- cli: self-documenting help -------
   [#"^Then the CLI help lists every command$"
    (fn [] (assert! (every? #(str/includes? (cli/help-text cli/commands) (:name %)) cli/commands)
                    "the CLI help omitted a command"))]
   [#"^Then the command list includes serve$"
    (fn [] (assert! (some #(= "serve" (:name %)) cli/commands) "serve is not a documented command"))]
  ])
