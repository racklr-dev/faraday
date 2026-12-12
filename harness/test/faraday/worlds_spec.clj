;; faraday.worlds-spec — the writ spec for faraday.harness.worlds-plan, the pure
;; half of the worlds installer: world-for names the worlds faraday installs
;; from and nothing else; parse-skill-md reads a SKILL.md's --- header and keeps
;; the rest as body; skill-bundle names a bundle from the front matter or the
;; folder it came from; hook-plan turns a settings.json's PreToolUse/PostToolUse
;; command handlers into invoke/pre and invoke/post hooks and skips an event
;; faraday has no seam for; extension-bundle takes a Gemini extension's manifest
;; and context file as a bundle and reports its mcp servers as skips. The
;; filesystem half (faraday.harness.worlds' detect and plan) is proved by the
;; tagged deftests and the BDD steps in spec/worlds_install.feature, which build
;; temp homes by hand.
(ns faraday.worlds-spec
  (:require [faraday.harness.worlds-plan :as w]
            [writ.spec :refer [spec ann law]]))

(spec faraday.harness.worlds-plan {:require :tested})

(ann world-for [Any -> Any])
(ann parse-skill-md [Any -> Any])
(ann skill-bundle [Any Any -> Any])
(ann hook-plan [Any Any -> Any])
(ann extension-bundle [Any Any -> Any])

;; ---- world-for ---------------------------------------------------------------

;; the three worlds faraday installs from are found by name
(law known-worlds-resolve
  (and (= "claude" (:name (w/world-for "claude")))
       (= "gemini" (:name (w/world-for "gemini")))
       (= "pi" (:name (w/world-for "pi")))))

;; a name that is not one of them resolves to nothing
(law unknown-world-is-nil
  (forall [n Any]
    (= nil (w/world-for (str "no-such-world-" n)))))

;; ---- parse-skill-md ----------------------------------------------------------

;; a file with no --- fence is all body and names nothing
(law no-fence-is-all-body
  (= {:body "Just guidance."} (w/parse-skill-md "Just guidance.")))

;; the header's keys are read, quoted values unquoted, and the body is what
;; follows the closing fence
(law front-matter-is-read
  (= {:body "\n\nYou weed."
      :name "weed"
      :description "Weed the garden."}
     (w/parse-skill-md "---\nname: weed\ndescription: \"Weed the garden.\"\n---\n\n\nYou weed.")))

;; ---- skill-bundle ------------------------------------------------------------

;; the front matter's name wins, and the guidance is the body
(law bundle-takes-its-name-from-the-front-matter
  (= {:name "weed" :guidance "You weed."}
     (w/skill-bundle {:name "weed" :body "You weed."} "folder-name")))

;; with no name in the file, the folder it came from names the bundle
(law bundle-falls-back-to-the-folder
  (= {:name "deploy" :guidance "Deploy."}
     (w/skill-bundle {:body "Deploy."} "deploy")))

;; an absent parse is still a bundle, named by the folder
(law bundle-from-nothing-is-the-folder
  (= {:name "ctx" :guidance ""} (w/skill-bundle nil "ctx")))

;; ---- hook-plan ---------------------------------------------------------------

;; a PreToolUse command handler is an invoke/pre gate running that command
(law pre-tool-use-is-invoke-pre
  (= [{:cell "invoke" :position "pre" :kind "gate" :gate "advisory"
       :how {:command "echo hi"}
       :why "Claude Code PreToolUse (Bash)"}]
     (-> (w/hook-plan "claude"
                      {"hooks" {"PreToolUse" [{"matcher" "Bash"
                                               "hooks" [{"type" "command"
                                                         "command" "echo hi"}]}]}})
         :hooks)))

;; an event faraday has no seam for is a skip carrying the reason
(law unknown-event-is-a-skip
  (let [r (w/hook-plan "claude" {"hooks" {"SessionStart"
                                          [{"hooks" [{"type" "command"
                                                      "command" "x"}]}]}})]
    (and (empty? (:hooks r))
         (= "SessionStart x" (:name (first (:skips r)))))))

;; settings with no hooks key plan to nothing at all
(law no-hooks-is-nothing
  (let [r (w/hook-plan "claude" {"theme" "dark"})]
    (and (empty? (:hooks r)) (empty? (:skips r)))))

;; ---- a Gemini extension ------------------------------------------------------

;; the manifest names the bundle and the context file is its guidance
(law extension-bundle-is-the-manifest-and-context
  (= {:bundle {:name "ctx" :guidance "Always read the docs."}}
     (select-keys (w/extension-bundle {"name" "ctx"} "Always read the docs.")
                  [:bundle])))

;; an mcp server is a skip by name, not a silent drop
(law extension-mcp-servers-are-skips
  (= [{:name "mcp docs"
       :reason "faraday has no seam for another agent's mcp servers"}]
     (:skips (w/extension-bundle {"mcpServers" {"docs" {"url" "u"}}} ""))))

;; an extension with no mcp servers carries no skips
(law extension-without-mcp-has-no-skips
  (empty? (:skips (w/extension-bundle {"name" "ctx"} "guidance"))))
