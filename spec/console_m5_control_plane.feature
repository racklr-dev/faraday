# racklr: nc-6973 (normal) | epic nc-B9BC faraday/console port
# M5: control-plane expansion
# Expand the console's control-plane surface beyond chat: runs board, sandbox list/stats, settings - the read endpoints the web app needs. Accept: each surface handler-tested against the harness fns.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.control-plane.

@covered-by faraday.console.control-plane
Feature: M5: control-plane expansion

    @covered-by faraday.console.control-plane/surfaces
  Scenario: the runs board sandbox list and settings are exposed
    Given the control-plane surface
    When the runs sandboxes and settings endpoints are read
    Then each returns the harness data the web app needs
