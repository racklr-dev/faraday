@covered-by faraday.harness.turn
Feature: Turn loop (transcript fold + action parsing)
  The chat's turn loop folds a long transcript to the context budget (old
  entries collapse to one summary line) and parses the model's EDN action.

    @covered-by faraday.harness.turn/build-messages
  Scenario: build-messages folds old entries to the context budget
    Given a fresh policy context
    Given a transcript of 5 entries
    When I build messages with a context budget of 2
    Then the folded summary names the dropped entry count

    @covered-by faraday.harness.turn/parse-action
  Scenario: parse-action reads an EDN map
    Given a fresh policy context
    Given the model content {:done "ok"}
    When I parse the action
    Then the action is {:done "ok"}

    @covered-by faraday.harness.turn/parse-action
  Scenario: parse-action reads a JSON tool-call with string keys
    Given a fresh policy context
    Given the model content is the JSON tool-call {"tool-call": {"name": "board", "args": {}}}
    When I parse the action
    Then the action is {:tool-call {:name "board" :args {}}}

    @covered-by faraday.harness.turn/run-turn!
  Scenario: an empty model reply is a fault, not an empty answer
    Given a fresh policy context
    Given a turn loop whose model returns an empty reply
    When I run the turn
    Then the turn faults with model returned an empty response
    And the turn is no longer busy

    @covered-by faraday.harness.turn/run-turn!
  Scenario: a throwing model call faults the turn without crashing
    Given a fresh policy context
    Given a turn loop whose model throws
    When I run the turn
    Then the turn faults with transport down
    And the turn is no longer busy

    @covered-by faraday.harness.turn/egress-hint
    @covered-by-test faraday.egress-hint-test/egress-hint-maps-denied-result-to-hitl-request
    @covered-by-test faraday.egress-hint-test/egress-hint-passes-through-non-egress-result
  Scenario: an egress-denied result surfaces a HITL request, not a bare error
    Given an egress-denied result {:kind :egress-denied :domain "api.example.com" :port 443}
    When egress-hint maps it
    Then the result carries :hitl-request {:kind :egress :domain "api.example.com" :port 443}
    And the error names the denied domain and port with a next step
    And a non-egress result passes through unchanged
