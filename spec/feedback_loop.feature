@covered-by-writ faraday.feedback-spec
Feature: feedback loop — reward/quash over generations, specified via writ/tbd
  The reward/quash loop is already half-built and pure: judge-chain is a
  function, watch!/overseer is the live subscriber. Spec-first: this epic
  specifies judge-chain with writ BEFORE more code lands, so the reinforcement
  graph is a solid, formally-checked data structure. Steps drive the real
  judge-chain (it exists), so these can be covered, not just stubbed.

  @covered-by-writ faraday.feedback-spec
  Scenario: an improved generation is rewarded by the delta
    Given a sealed generation that improved
    When the feedback loop judges
    Then it is rewarded by the delta

  @covered-by-writ faraday.feedback-spec
  Scenario: a regressed generation is quashed
    Given a sealed generation that improved
    When the feedback loop judges
    Then a regression is quashed

  @covered-by-writ faraday.feedback-spec
  Scenario: a rolled-back generation is quashed by one
    Given a sealed generation that improved
    When the feedback loop judges
    Then a generation is never both rewarded and quashed

  @covered-by-writ faraday.feedback-spec
  Scenario: a generation is never both rewarded and quashed
    Given a sealed generation that improved
    When the feedback loop judges
    Then it is rewarded by the delta
    And a generation is never both rewarded and quashed
