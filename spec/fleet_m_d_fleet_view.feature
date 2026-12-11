# racklr: nc-38CC (normal) | epic nc-2BD8 faraday fleet
# M-d: fleet view - hosts -> sandboxes -> threads
# The console's vms board becomes the fleet view: hosts -> sandboxes -> threads, drilled from the registry. Accept: the view renders the two-gateway fixture.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.fleet-view.

@covered-by faraday.console.fleet-view
Feature: M-d: fleet view - hosts -> sandboxes -> threads

    @covered-by faraday.console.fleet-view/drill
  Scenario: the fleet view renders hosts sandboxes and threads
    Given a two-gateway fixture
    When the fleet view renders from the registry
    Then hosts drill to sandboxes and threads
