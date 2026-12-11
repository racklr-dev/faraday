# racklr: nc-C407 (normal) | epic nc-B9BC faraday/console port
# M6: checkpoints + export from the console
# Checkpoints and export reachable from the UI (session export, world checkpoint) - the UI face of the portability seams. Accept: an export action returns a bundle the tests can re-import.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.export.

@covered-by faraday.console.export
Feature: M6: checkpoints + export from the console

    @covered-by faraday.console.export/bundle
  Scenario: an export action returns a re-importable bundle
    Given a session open in the console
    When an export action is triggered
    Then a bundle is returned that the tests can re-import
