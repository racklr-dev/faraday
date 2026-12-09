;; faraday.bdd.tui-steps — Gherkin steps for the TUI tool-call-line feature
;; (spec/console_tui_rendering.feature). Drives the pure faraday.tui renderers
;; their @covered-by-test deftests pin: shorten-path (last three directory
;; components + filename, ellipsis-prefixed when truncated; short paths intact)
;; and tool-call-line (tool + shortened path + verbatim status/exit/line-count).
;; Hermetic: no terminal. The Scenario Outlines' Examples use `/` paths (no `|`,
;; so jolt.gherkin's table parser keeps them whole).
(ns faraday.bdd.tui-steps
  (:require [clojure.string :as str]
            [faraday.tui :as tui]
            [jolt.gherkin :as g]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(def defs
  [;; -- setup: the tool call line under test --------------------------------
   [#"^Given a TUI tool call line for \"([^\"]+)\" with path \"([^\"]+)\"$"
    (fn [tool path] (swap! ctx assoc :tool tool :path path) true)]
   [#"^And the tool call is \"([^\"]+)\" with exit code \"([^\"]+)\" and \"([^\"]+)\"$"
    (fn [status exit lines-phrase]
      (swap! ctx assoc :status status :exit exit
             :lines (str/replace lines-phrase #" lines$" ""))
      true)]
   ;; -- render ---------------------------------------------------------------
   [#"^When the TUI renders the tool call line$"
    (fn [] (let [c @ctx
                 line (tui/tool-call-line {:tool (:tool c) :path (:path c)
                                           :status (:status c) :exit (:exit c)
                                           :lines (:lines c)})]
             (swap! ctx assoc :line line :displayed (tui/shorten-path (:path c)))
             true))]
   ;; -- assertions -----------------------------------------------------------
   [#"^Then the displayed path is \"([^\"]+)\"$"
    (fn [displayed]
      (assert! (= displayed (:displayed @ctx))
               (str "displayed path: " (pr-str (:displayed @ctx))))
      true)]
   [#"^And the tool call line does not contain the full path \"([^\"]+)\"$"
    (fn [path]
      (assert! (not (str/includes? (:line @ctx) path))
               (str "the line still contains the full path: " (pr-str (:line @ctx))))
      true)]
   [#"^And the line still shows the tool name \"([^\"]+)\"$"
    (fn [tool]
      (assert! (str/includes? (:line @ctx) tool)
               (str "the line hides the tool name: " (pr-str (:line @ctx))))
      true)]
   [#"^And the line still shows status \"([^\"]+)\"$"
    (fn [status]
      (assert! (str/includes? (:line @ctx) status)
               (str "the line hides the status: " (pr-str (:line @ctx))))
      true)]
   [#"^And the line still shows exit code \"([^\"]+)\"$"
    (fn [exit]
      (assert! (str/includes? (:line @ctx) (str "exit " exit))
               (str "the line hides the exit code: " (pr-str (:line @ctx))))
      true)]
   [#"^And the line still shows line count \"([^\"]+)\"$"
    (fn [count]
      (assert! (str/includes? (:line @ctx) count)
               (str "the line hides the line count: " (pr-str (:line @ctx))))
      true)]])
