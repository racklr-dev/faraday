@covered-by faraday.agent.failure
@covered-by-writ faraday.agent-failure-spec
Feature: Failure reflection (dirge failure_tracker)
  The turn loop counts consecutive errored tool results and, at the threshold,
  nudges the model to step back and reflect instead of retrying the same way.

    @covered-by faraday.agent.failure/failure-streak
    @covered-by-writ faraday.agent-failure-spec
  Scenario: three consecutive failures reach the reflection threshold
    Given three errored tool results
    When I compute the failure streak
    Then the streak is 3
    And the loop should reflect

    @covered-by faraday.agent.failure/failure-streak
  Scenario: a success resets the streak
    Given two errors then a success then one error
    When I compute the failure streak
    Then the streak is 1
    And the loop should not reflect
