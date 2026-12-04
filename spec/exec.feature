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

    @covered-by faraday.harness.guard/mutating-shell?
  Scenario: repo-mutating commands do mutate
    Given a fresh policy context
    Then the command ["git" "checkout" "main"] is mutating
    And the command ["touch" "x"] is mutating
