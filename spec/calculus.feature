@covered-by faraday.calculus.summary faraday.calculus.budget faraday.calculus.prune
Feature: Context calculus (budget, summary, prune)
  The token-window and summary machinery that compaction sits on: the summary
  budget clamps to a sane band, the compression schema names its seven
  sections, and a long tool output prunes to a one-line summary while a short
  one passes through.

  Scenario: the summary budget clamps low inputs to the floor
    Given a fresh policy context
    When I compute the summary budget for 100 tokens
    Then the budget is 200

  Scenario: the summary budget clamps high inputs to the ceiling
    Given a fresh policy context
    When I compute the summary budget for 100000 tokens
    Then the budget is 2000

  Scenario: the compression schema has seven sections
    Given a fresh policy context
    Then the compression schema has 7 sections

  Scenario: the summary prompt names the sections
    Given a fresh policy context
    When I build the summary prompt
    Then the prompt names the Active Task section
    And the prompt names the Blocked section

  Scenario: a long tool output prunes to a one-line summary
    Given a fresh policy context
    When I prune a read of 1000 chars with threshold 100
    Then the pruned output is a one-line summary

  Scenario: a short tool output passes through unchanged
    Given a fresh policy context
    When I prune a read of 10 chars with threshold 100
    Then the pruned output is unchanged
