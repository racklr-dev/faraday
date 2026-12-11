# racklr: nc-980D (normal) | epic nc-2BD8 faraday fleet
# M-c: host registry - one console over N gateways
# Every host runs the same systemd gateway service (deploy/ ships one unit); the console fans out queries and mirrors HTTP/SSE from N hosts. Admission + egress stay per-host. Accept: a two-gateway functional test fans one request to both and merges responses.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.fleet.registry.

@covered-by faraday.fleet.registry
Feature: M-c: host registry - one console over N gateways

    @covered-by faraday.fleet.registry/fan-out
  Scenario: a request fans out to both gateways and merges
    Given two registered gateways
    When a query is fanned out
    Then both gateways respond and the responses merge
