@covered-by faraday.harness.turn
Feature: Turn loop (transcript fold + action parsing)
  The chat's turn loop folds a long transcript to the context budget (old
  entries collapse to one summary line) and parses the model's EDN action.

  Scenario: build-messages folds old entries to the context budget
    Given a fresh policy context
    Given a transcript of 5 entries
    When I build messages with a context budget of 2
    Then the folded summary names the dropped entry count

  Scenario: parse-action reads an EDN map
    Given a fresh policy context
    Given the model content {:done "ok"}
    When I parse the action
    Then the action is {:done "ok"}
