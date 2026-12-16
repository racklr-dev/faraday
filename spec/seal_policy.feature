Feature: The seal policy measures efficiency and guards the chain
  A generation is sealed only when the run that followed the candidate change
  does not regress tokens-per-call against the last sealed generation.

    @covered-by faraday.harness.seal-core/run-metrics
    @covered-by-writ faraday.seal-core-spec
    @covered-by-test faraday.seal-core-test/run-metrics-measures-tokens-per-call
  Scenario: a run is measured in tokens per tool-call
    Given a run with 2 tool-calls and 100 tokens
    Then it measures 50 tokens per call

    @covered-by faraday.harness.seal-core/regressed?
    @covered-by-writ faraday.seal-core-spec
    @covered-by-test faraday.seal-core-test/regressed-compares-tokens-per-call
  Scenario: fewer tokens per call than the baseline is not a regression
    Given a baseline of 50 tokens per call
    When the new run measures 40 tokens per call
    Then it is not a regression

    @covered-by faraday.harness.seal-core/regressed?
    @covered-by-writ faraday.seal-core-spec
    @covered-by-test faraday.seal-core-test/regressed-compares-tokens-per-call
  Scenario: more tokens per call than the baseline regresses
    Given a baseline of 40 tokens per call
    When the new run measures 50 tokens per call
    Then it is a regression
