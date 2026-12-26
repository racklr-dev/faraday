@covered-by faraday.harness.self
Feature: Improvement-note quench (negative reward, survival loop)
  A note the operator keeps correcting is a bad belief: each intervention is
  a negative reward that demotes it, and past a threshold it is disabled —
  not deleted — so the harness stops leaning on it and it stops riding every
  request.

    @covered-by faraday.harness.self/quench-improvement!
    @covered-by-test faraday.self-test/repeated-quenches-disable-the-note
  Scenario: repeated quenches disable the note
    Given a fresh policy context
    Given an improvement note always egress github.com
    When the operator quenches it 3 times
    Then the note is disabled
    And the note no longer rides the request

  @covered-by-test faraday.self-test/a-fresh-note-is-active
  @covered-by-test faraday.self-test/quench-demotes-then-disables
