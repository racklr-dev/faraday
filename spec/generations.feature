Feature: Generations are numbered world-dump seals with rollback
  seal-generation! world-dumps the harness and writes a numbered manifest;
  rollback-generation! restores a sealed epoch over world.jimg.

    @covered-by faraday.harness.self/seal-generation!
    @covered-by faraday.harness.self/rollback-generation!
  Scenario: a sealed generation can be rolled back
    Given the bus is empty
    When I seal a generation in /tmp/faraday-gen-spec with note spec
    When I roll back to generation 1
    Then world.jimg is restored
