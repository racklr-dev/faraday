# racklr: nc-2AB2 (high) | epic nc-BE33 faraday cells
# marketplace repo: racklr-dev/faraday-marketplace seed index
# Scaffold the operator-owned index repo (decision 12): cells.edn format-1 cells list + README (entry schema, how to publish) + one example entry; register as a source (hub add-source). Accept: hub browse lists the seed entries; check-update runs clean.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.cells.marketplace.

@covered-by faraday.cells.marketplace
Feature: marketplace repo: racklr-dev/faraday-marketplace seed index

    @covered-by faraday.cells.marketplace/browse
  Scenario: hub browse lists the seed entries
    Given the faraday-marketplace seed index
    When hub browse runs against the index
    Then the seed entries are listed

    @covered-by faraday.cells.marketplace/check-update
  Scenario: check-update runs clean
    Given the seed index registered as a source
    When check-update runs
    Then it completes clean
