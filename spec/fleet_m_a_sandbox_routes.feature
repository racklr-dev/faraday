# racklr: nc-2572 (normal) | epic nc-2BD8 faraday fleet
# M-a: route the sandbox pool - /sandboxes endpoints
# Route the existing backend fns (runtime/list-sandboxes, pool-stats, plane-stats) behind /sandboxes list/stats/hibernate/restore/destroy. Accept: each endpoint handler-tested against a fake pool.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.fleet.sandboxes.

@covered-by faraday.fleet.sandboxes
Feature: M-a: route the sandbox pool - /sandboxes endpoints

    @covered-by faraday.fleet.sandboxes/routes
  Scenario: list stats hibernate restore and destroy are routed
    Given a fake sandbox pool
    When the /sandboxes endpoints are invoked
    Then list stats hibernate restore and destroy are each handled
