# racklr: nc-4730 (normal) | epic nc-BE33 faraday cells
# M8: console marketplace surface - browse, install, enable/disable, update compare
# The cells tab in the console: browse the index, install (pinned), enable/disable, and update through the nodecode Default-updated compare flow (old default vs local text, Keep mine / Take new). Accept: install then enable then check-update then update round-trip handler-tested.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.marketplace.

@covered-by faraday.console.marketplace
Feature: M8: console marketplace surface - browse, install, enable/disable, update compare

    @covered-by faraday.console.marketplace/round-trip
  Scenario: install enable check-update and update round-trip
    Given the cells tab in the console
    When a cell is installed enabled checked and updated
    Then the Default-updated compare flow resolves Keep mine or Take new
