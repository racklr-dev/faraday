Feature: The pavlov overseer reinforces and quashes the improvement chain
  A sealed generation that improved tokens-per-call is rewarded by the delta;
  a regressed generation or a rollback is quashed.

    @covered-by faraday.harness.seal-core/judge-chain
    @covered-by-writ faraday.seal-core-spec
    @covered-by-test faraday.seal-core-test/judge-chain-rewards-and-quashes
  Scenario: an improving generation is rewarded by its delta
    Given sealed generations with tokens-per-call 50,40
    Then the overseer rewards generation 2 by 10

    @covered-by faraday.harness.seal-core/judge-chain
    @covered-by-writ faraday.seal-core-spec
    @covered-by-test faraday.seal-core-test/judge-chain-rewards-and-quashes
  Scenario: a regressing generation is quashed
    Given sealed generations with tokens-per-call 40,50
    Then the overseer quashes generation 2
