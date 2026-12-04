@covered-by faraday.harness.image
Feature: World image (snapshot / restore)
  A live session value dumps to a portable jolt image and reads back intact,
  so a run can checkpoint to disk and resume (or be inspected) in another
  process.

    @covered-by faraday.harness.image/snapshot!
  Scenario: a snapshot restores to the same value
    Given a fresh policy context
    When I snapshot the value {:transcript ["hello"]}
    Then restoring it returns the same value
