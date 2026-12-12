# racklr: nc-50F9 (high) | epic nc-BE33 faraday cells
# cell loader: harness loads enabled cells' provides at boot
# The gap that makes the marketplace real: at boot the harness reads enabled cells from the store and registers their provides - tools, commands, hooks, routes, settings - into the runtime; off cells stay out; a failing cell degrades (log + skip), never crashes boot. Accept: an installed+enabled demo cell's tool appears in list_tools; a disabled cell's tool does not.
#
# GREEN: the loader lives in faraday.cells.loader, its pure planning seams in
# faraday.cells.loader-plan (provides-tools, cell-plan, tool-spec-for/
# tool-specs-for - all total, writ-proven). The impure boot-load! registers each
# loading cell's tools - resolving their exec from the cell's own src - degrading per cell (log + skip) so boot never
# crashes over a cell. The harness wires it in faraday.harness.tools (the
# catalog concatenates cell tools beside static + skill tools; cell-exec
# dispatches) and faraday.harness.chat's setup-chat boots it - the one place
# the chat's tools are wired. The steps build temp stores by hand and assert
# through the real list_tools; the laws are writ-proven by
# faraday.cells-loader-spec; the tagged deftests are
# cells/test/faraday/cells_step_test.clj (make test).

@covered-by faraday.cells.loader
Feature: cell loader: harness loads enabled cells' provides at boot

    @covered-by faraday.cells.loader/enabled
    @covered-by-writ faraday.cells-loader-spec
    @covered-by-test faraday.cells-step-test/enabled-cells-load-their-tools
  Scenario: an enabled cell's tool appears in list_tools
    Given an installed and enabled demo cell
    When the harness boots and loads cells
    Then the cell's tool appears in list_tools

    @covered-by faraday.cells.loader/disabled
    @covered-by-test faraday.cells-step-test/disabled-cells-stay-out
  Scenario: a disabled cell's tool does not appear
    Given a cell that is installed but disabled
    When the harness boots
    Then the disabled cell's tool is absent from list_tools

    @covered-by faraday.cells.loader/degrade
    @covered-by-test faraday.cells-step-test/failing-cells-degrade
    @covered-by-test faraday.cells-step-test/unresolvable-tools-degrade
    @covered-by-test faraday.cells-step-test/boot-resets-the-registry
  Scenario: a failing cell degrades without crashing boot
    Given a cell whose provides throw at load
    When the harness boots
    Then boot logs and skips the cell and does not crash
