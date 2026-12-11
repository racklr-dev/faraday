# racklr: nc-50F9 (high) | epic nc-BE33 faraday cells
# cell loader: harness loads enabled cells' provides at boot
# The gap that makes the marketplace real: at boot the harness reads enabled cells from the store and registers their provides - tools, commands, hooks, routes, settings - into the runtime; off cells stay out; a failing cell degrades (log + skip), never crashes boot. Accept: an installed+enabled demo cell's tool appears in list_tools; a disabled cell's tool does not.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.cells.loader.

@covered-by faraday.cells.loader
Feature: cell loader: harness loads enabled cells' provides at boot

    @covered-by faraday.cells.loader/enabled
  Scenario: an enabled cell's tool appears in list_tools
    Given an installed and enabled demo cell
    When the harness boots and loads cells
    Then the cell's tool appears in list_tools

    @covered-by faraday.cells.loader/disabled
  Scenario: a disabled cell's tool does not appear
    Given a cell that is installed but disabled
    When the harness boots
    Then the disabled cell's tool is absent from list_tools

    @covered-by faraday.cells.loader/degrade
  Scenario: a failing cell degrades without crashing boot
    Given a cell whose provides throw at load
    When the harness boots
    Then boot logs and skips the cell and does not crash
