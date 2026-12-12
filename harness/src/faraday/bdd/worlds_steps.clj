;; faraday.bdd.worlds-steps — Gherkin step defs for
;; spec/worlds_install.feature: installing another coding agent's skills,
;; extensions and hooks into faraday. Each step builds a temp home by hand — a
;; claude skill folder and settings.json, a pi skill, a gemini extension with an
;; mcp server — plans it through the real faraday.harness.worlds, and asserts on
;; the plan. The operator's own homes are never read and nothing is written.
(ns faraday.bdd.worlds-steps
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.data.json :as json]
            [faraday.harness.worlds :as w]
            [tbd :as g])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def assert! g/assert!)

(defonce ^:private ctx (atom {}))

(defn- tmp
  "A fresh temp dir standing in for an agent's home."
  [prefix]
  (.getAbsolutePath (.toFile (Files/createTempDirectory prefix
                                                        (make-array FileAttribute 0)))))

(defn- write!
  "Write text to rel under a home, making the parents."
  [home rel text]
  (let [f (io/file home rel)]
    (.mkdirs (.getParentFile ^java.io.File f))
    (spit f text)
    f))

(def claude-skill
  "---\nname: weed\ndescription: \"Weed the garden.\"\n---\n\n# Weed\n\nYou weed the garden.\n")

(def raw-defs
  [[#"^Given a claude home holding a skill folder with a SKILL\.md$"
    (fn []
      (let [h (tmp "worlds-claude-")]
        (write! h ".claude/skills/weed/SKILL.md" claude-skill)
        (swap! ctx assoc :home h :world "claude")
        true))]

   [#"^Given a pi home holding skills under \.pi/agent/skills$"
    (fn []
      (let [h (tmp "worlds-pi-")]
        (write! h ".pi/agent/skills/deploy/SKILL.md"
                 "---\ndescription: deploy it\n---\n\nDeploy the thing.\n")
        (swap! ctx assoc :home h :world "pi")
        true))]

   [#"^Given a home whose settings\.json carries a PreToolUse command hook$"
    (fn []
      (let [h (tmp "worlds-hooks-")]
        (write! h ".claude/settings.json"
                (json/write-str {"hooks" {"PreToolUse"
                                          [{"matcher" "Bash"
                                            "hooks" [{"type" "command"
                                                      "command" "echo hi"}]}]}}))
        (swap! ctx assoc :home h :world "claude")
        true))]

   [#"^Given a gemini extension declaring an mcp server$"
    (fn []
      (let [h (tmp "worlds-gemini-")]
        (write! h ".gemini/extensions/ctx/gemini-extension.json"
                (json/write-str {"name" "ctx" "contextFileName" "GEMINI.md"
                                 "mcpServers" {"docs" {"url" "http://x"}}}))
        (write! h ".gemini/extensions/ctx/GEMINI.md" "Always read the docs.\n")
        (swap! ctx assoc :home h :world "gemini")
        true))]

   [#"^Given a world faraday does not know$"
    (fn []
      (swap! ctx assoc :home (tmp "worlds-unknown-") :world "nonsense")
      true)]

   [#"^When faraday plans (?:the|its) install$"
    (fn []
      (let [{:keys [home world]} @ctx]
        (swap! ctx assoc :plan (w/plan world home))
        true))]

   [#"^Then the plan carries one bundle named from the SKILL\.md$"
    (fn []
      (let [{:keys [plan]} @ctx]
        (assert! (= 1 (count (:bundles plan)))
                 (str "expected one bundle, got " (pr-str (:bundles plan))))
        (assert! (= "weed" (:name (first (:bundles plan))))
                 (str "the bundle was not named from the front matter: "
                      (pr-str (:bundles plan))))
        true))]

   [#"^Then the bundle's guidance is the SKILL\.md body$"
    (fn []
      (let [{:keys [plan]} @ctx]
        (assert! (= "# Weed\n\nYou weed the garden."
                    (:guidance (first (:bundles plan))))
                 (str "the guidance was not the body: "
                      (pr-str (:bundles plan))))
        true))]

   [#"^Then the plan carries the pi skills$"
    (fn []
      (let [{:keys [plan]} @ctx]
        (assert! (= ["deploy"] (mapv :name (:bundles plan)))
                 (str "pi's skill was not found under .pi/agent/skills: "
                      (pr-str plan)))
        true))]

   [#"^Then the plan names pi as the world it read$"
    (fn []
      (let [{:keys [plan]} @ctx]
        (assert! (= "pi" (:world plan))
                 (str "the plan did not name its world: " (pr-str (:world plan))))
        true))]

   [#"^Then the plan carries an invoke/pre hook running that command$"
    (fn []
      (let [{:keys [plan]} @ctx
            hk (first (:hooks plan))]
        (assert! (= {:cell "invoke" :position "pre" :kind "gate" :gate "advisory"
                     :how {:command "echo hi"}
                     :why "Claude Code PreToolUse (Bash)"}
                    hk)
                 (str "the hook was not an invoke/pre gate on that command: "
                      (pr-str (:hooks plan))))
        true))]

   [#"^Then the hook's why names the world and the event$"
    (fn []
      (let [hk (first (:hooks (:plan @ctx)))]
        (assert! (and (str/includes? (:why hk) "Claude Code")
                      (str/includes? (:why hk) "PreToolUse"))
                 (str "the why did not name the world and the event: "
                      (pr-str (:why hk))))
        true))]

   [#"^Then the plan skips it by name$"
    (fn []
      (let [{:keys [plan]} @ctx]
        (assert! (some #(= "mcp docs" (:name %)) (:skips plan))
                 (str "the mcp server was not skipped by name: "
                      (pr-str (:skips plan))))
        true))]

   [#"^Then the skip says why$"
    (fn []
      (let [sk (first (filter #(= "mcp docs" (:name %)) (:skips (:plan @ctx))))]
        (assert! (re-find #"mcp servers" (:reason sk))
                 (str "the skip did not say why: " (pr-str sk)))
        true))]

   [#"^Then the plan refuses it by name$"
    (fn []
      (let [{:keys [plan world]} @ctx]
        (assert! (:refused? plan) "an unknown world was not refused")
        (assert! (= world (:world plan))
                 (str "the refusal did not name what was asked: "
                      (pr-str (:world plan))))
        true))]])

(def defs raw-defs)
