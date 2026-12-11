@covered-by faraday.harness.exec faraday.harness.guard
Feature: Host exec (dump-guard + mutation classification)
  The host executor guards against a whole-file dump flooding the model's
  context, and the guard classifies which shell commands change files (so a
  memoized read-only result can be invalidated).

    @covered-by faraday.harness.exec/host-exec
  Scenario: a whole-file cat is refused with guidance
    Given a fresh policy context
    When the host executes ["cat" "file"]
    Then it is refused with a whole-file warning

    @covered-by faraday.harness.guard/mutating-shell?
  Scenario: read-only commands do not mutate
    Given a fresh policy context
    Then the command ["git" "status"] is read-only
    And the command ["git" "log" "--oneline"] is read-only

    @covered-by faraday.harness.exec/oversized-argv-guard
    @covered-by-test faraday.exec-argv-test/oversized-argv-guard-refuses-huge-inline-payload
    @covered-by-test faraday.exec-argv-test/oversized-argv-guard-allows-normal-argv
  Scenario: an oversized argv is refused before spawn with by-reference guidance
    Given an argv carrying a 200 KiB inline string
    When the exec seam checks it against the 128 KiB ceiling
    Then it is refused with E2BIG guidance to write the payload to /tmp and pass it by reference
    And an argv within the ceiling produces no guard message

    @covered-by faraday.harness.guard/mutating-shell?
  Scenario: repo-mutating commands do mutate
    Given a fresh policy context
    Then the command ["git" "checkout" "main"] is mutating
    And the command ["touch" "x"] is mutating
