# racklr: nc-6A28 (normal) | epic nc-2BD8 faraday fleet
# home bundle: settings + cells + store as one tar.gz
# The third export unit (port-plan section 6): nodecode profile-style home backup/restore - settings + cells (+ optionally store and keys) as one tar.gz, redact-cfg before it leaves a machine. Accept: export->import round-trip restores settings and cells into a fresh home.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.fleet.home-bundle.

@covered-by faraday.fleet.home-bundle
Feature: home bundle: settings + cells + store as one tar.gz

    @covered-by faraday.fleet.home-bundle/round-trip
  Scenario: export and import round-trip into a fresh home
    Given a home with settings and cells
    When the home bundle is exported and imported into a fresh home
    Then settings and cells are restored with redact-cfg applied
