;; faraday.worlds-test — hermetic tests for faraday.harness.worlds: the install
;; plan for another coding agent's home. Temp homes are built by hand (a claude
;; skill folder and settings, a pi skill, a gemini extension with an mcp
;; server), so the operator's real homes and the network are untouched. The
;; pure half — parse-skill-md, skill-bundle, hook-plan, world-for — is
;; writ-proven by harness/test/faraday/worlds_spec.clj.
(ns faraday.worlds-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [clojure.data.json :as json]
            [faraday.harness.worlds :as w])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- home
  "A fresh temp directory to stand in for an agent's home."
  [prefix]
  (.getAbsolutePath (.toFile (Files/createTempDirectory prefix
                                                        (make-array FileAttribute 0)))))

(defn- write!
  "Write text to rel under home, making the parents."
  [home rel text]
  (let [f (io/file home rel)]
    (.mkdirs (.getParentFile ^java.io.File f))
    (spit f text)
    f))

(deftest a-claude-skill-folder-becomes-a-bundle
  (let [h (home "worlds-claude-")]
    (write! h ".claude/skills/weed/SKILL.md"
            "---\nname: weed\ndescription: \"Weed the garden.\"\n---\n\n# Weed\n\nYou weed.\n")
    (let [p (w/plan "claude" h)]
      (is (:present? p) "a home holding a skill is that agent's home")
      (is (= [{:name "weed" :guidance "# Weed\n\nYou weed."}] (:bundles p))
          "the SKILL.md should become one bundle named from its front matter")
      (testing "a folder with no front matter is named by its folder"
        (write! h ".claude/skills/plain/SKILL.md" "Just guidance.\n")
        (is (= "plain" (:name (some (fn [b] (when (= "plain" (:name b)) b))
                                    (:bundles (w/plan "claude" h)))))
            "the folder name is the bundle's name when the file says nothing")))))

(deftest a-pi-home-is-read-from-its-own-root
  (let [h (home "worlds-pi-")]
    (write! h ".pi/agent/skills/deploy/SKILL.md"
            "---\ndescription: deploy it\n---\n\nDeploy the thing.\n")
    (let [p (w/plan "pi" h)]
      (is (= "pi" (:world p)) "the plan names the world it read")
      (is (= ["deploy"] (map :name (:bundles p)))
          "pi keeps its skills under .pi/agent/skills")
      (is (= "Deploy the thing." (:guidance (first (:bundles p))))
          "the guidance is the SKILL.md body, named by the folder"))))

(deftest a-settings-hook-becomes-a-faraday-hook
  (let [h (home "worlds-hooks-")]
    (write! h ".claude/settings.json"
            (json/write-str {"hooks" {"PreToolUse" [{"matcher" "Bash"
                                                     "hooks" [{"type" "command"
                                                               "command" "echo hi"}]}]
                                      "SessionStart" [{"hooks" [{"type" "command"
                                                                 "command" "x"}]}]}}))
    (let [p (w/plan "claude" h)
          hk (first (:hooks p))]
      (is (= {:cell "invoke" :position "pre" :kind "gate" :gate "advisory"
              :how {:command "echo hi"}
              :why "Claude Code PreToolUse (Bash)"}
             hk)
          "a PreToolUse command hook is an invoke/pre gate running that command")
      (is (some #(= "SessionStart x" (:name %)) (:skips p))
          "an event faraday has no seam for is skipped, not guessed at"))))

(deftest an-mcp-server-is-skipped-not-installed
  (let [h (home "worlds-gemini-")]
    (write! h ".gemini/extensions/ctx/gemini-extension.json"
            (json/write-str {"name" "ctx" "contextFileName" "GEMINI.md"
                             "mcpServers" {"docs" {"url" "http://x"}}}))
    (write! h ".gemini/extensions/ctx/GEMINI.md" "Always read the docs.\n")
    (let [p (w/plan "gemini" h)]
      (is (= [{:name "ctx" :guidance "Always read the docs."}] (:bundles p))
          "the extension's context file becomes the bundle's guidance")
      (is (= [{:name "mcp docs"
               :reason "faraday has no seam for another agent's mcp servers"}]
             (:skips p))
          "an mcp server is reported by name rather than silently dropped"))))

(deftest an-unknown-world-is-refused-by-name
  (let [p (w/plan "nonsense" (home "worlds-unknown-"))]
    (is (:refused? p) "an unknown world is refused")
    (is (= "nonsense" (:world p)) "the refusal names what was asked for")
    (is (re-find #"claude, gemini, pi" (:reason (first (:skips p))))
        "and says which worlds faraday does install from"))
  (testing "a home that is not that agent's is reported absent, not empty"
    (let [p (w/plan "claude" (home "worlds-empty-"))]
      (is (false? (:present? p)) "no evidence, no home")
      (is (re-find #"no Claude Code home" (:reason (first (:skips p))))
          "the skip says where it looked"))))
