# faraday worlds: install another coding agent's skills, extensions and hooks
# faraday's ecosystem already takes hooks (hook-add! through the gate seam) and
# skills (.skills/*.clj via defskill), but everything in it is written by hand.
# The coding agents an operator already runs — Claude Code, Gemini CLI, pi — keep
# their own: skills as folders holding a SKILL.md, Gemini's as extension
# manifests, hooks as entries in a settings.json. faraday.harness.worlds reads
# those homes and plans the install: each skill becomes a faraday skill bundle
# (name and guidance from the SKILL.md), each hook becomes a hook-add! shape
# (cell/position/kind/how), and anything that has no faraday equivalent — an MCP
# server, a provider key — is reported as skipped rather than silently dropped.
# Accept: a hand-built home plans into bundles and hooks, and the plan names
# what it skipped and why.

@covered-by faraday.harness.worlds
Feature: install another agent's skills, extensions and hooks into faraday

    @covered-by faraday.harness.worlds-plan/parse-skill-md
    @covered-by-writ faraday.worlds-spec
    @covered-by-test faraday.worlds-test/a-claude-skill-folder-becomes-a-bundle
  Scenario: a Claude skill folder becomes a faraday skill bundle
    Given a claude home holding a skill folder with a SKILL.md
    When faraday plans the install
    Then the plan carries one bundle named from the SKILL.md
    And the bundle's guidance is the SKILL.md body

    @covered-by faraday.harness.worlds/detect
    @covered-by-writ faraday.worlds-spec
    @covered-by-test faraday.worlds-test/a-pi-home-is-read-from-its-own-root
  Scenario: a pi home is read from its own root
    Given a pi home holding skills under .pi/agent/skills
    When faraday plans the install
    Then the plan carries the pi skills
    And the plan names pi as the world it read

    @covered-by faraday.harness.worlds-plan/hook-plan
    @covered-by-writ faraday.worlds-spec
    @covered-by-test faraday.worlds-test/a-settings-hook-becomes-a-faraday-hook
  Scenario: a settings hook becomes a faraday hook
    Given a home whose settings.json carries a PreToolUse command hook
    When faraday plans the install
    Then the plan carries an invoke/pre hook running that command
    And the hook's why names the world and the event

    @covered-by faraday.harness.worlds/plan
    @covered-by-writ faraday.worlds-spec
    @covered-by-test faraday.worlds-test/an-mcp-server-is-skipped-not-installed
  Scenario: something with no faraday equivalent is reported, not installed
    Given a gemini extension declaring an mcp server
    When faraday plans the install
    Then the plan skips it by name
    And the skip says why

    @covered-by faraday.harness.worlds-plan/world-for
    @covered-by-writ faraday.worlds-spec
    @covered-by-test faraday.worlds-test/an-unknown-world-is-refused-by-name
  Scenario: an unknown world is refused by name
    Given a world faraday does not know
    When faraday plans its install
    Then the plan refuses it by name
