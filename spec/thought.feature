@covered-by faraday.harness.thought
Feature: The thinking card
  The model's reasoning used to stream into the same unlabeled region as the
  answer, and vanished when the answer landed. Now it has a card of its own.
  While the thought arrives, the header says so and the last four rows show;
  when the answer lands, the finished thought rides onto it, so the transcript
  keeps what the model thought.

    @covered-by faraday.harness.thought/header
  Scenario: a thought still arriving says so
    Given a thought still arriving with the lines "one|two"
    When I render the thought card
    Then the card header is "Thinking…"

    @covered-by faraday.harness.thought/header
  Scenario: a settled thought does not
    Given a settled thought with the lines "one|two"
    When I render the thought card
    Then the card header is "Thought"

    @covered-by faraday.harness.thought/rows
  Scenario: the tail folds to four rows
    Given a thought still arriving with the lines "one|two|three|four|five|six"
    When I render the thought card
    Then the card rows are "three|four|five|six"

    @covered-by faraday.harness.thought/expand
  Scenario: a carried thought seats ahead of its answer
    Given an assistant answer "Hi there" carrying the thought "hm"
    When I seat the transcript
    Then the first entry is a thinking card

    @covered-by faraday.harness.stream/delta-events
  Scenario: a transport delta splits into the two channels
    Given a transport delta with reasoning "hm" and answer "Hi"
    When I split the delta into stream events
    Then the event kinds are "thinking-chunk,answer-chunk"

    @covered-by faraday.harness.stream/delta-events
  Scenario: an empty delta clears both live regions
    Given an empty transport delta
    When I split the delta into stream events
    Then both live regions clear
