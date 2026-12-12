# racklr: nc-4730 (normal) | epic nc-BE33 faraday cells
# M8: console marketplace surface - browse, install, enable/disable, update compare
# The cells tab in the console: browse the index, install (pinned), enable/disable, and update through the nodecode Default-updated compare flow (old default vs local text, Keep mine / Take new). Accept: install then enable then check-update then update round-trip handler-tested.
#
# GREEN: the console's cells tab is the marketplace surface. faraday.cells.
# surface is its pure seam - browse rows merging the index with the store, and
# the Default-updated compare flow (file drift, the cell's :up-to-date /
# :clean / :drifted state, the Keep mine / Take new resolution), total and
# writ-proven by faraday.cells-surface-spec. The impure side is
# faraday.cells.hub's compare! and resolve-update! - the git texts over the
# real clone, the resolution applied through install/update!. The steps build
# a temp git repo, index, hub home and store and drive the round-trip through
# them; the tagged deftests are
# cells/test/faraday/cells_surface_step_test.clj (make test); the console's
# endpoints (faraday.console.handler) dispatch to the same seams.

@covered-by faraday.console.marketplace
Feature: M8: console marketplace surface - browse, install, enable/disable, update compare

    @covered-by faraday.console.marketplace/round-trip
    @covered-by-writ faraday.cells-surface-spec
    @covered-by-test faraday.cells-surface-step-test/compare-flow-reads-the-pins-and-flags-drift
    @covered-by-test faraday.cells-surface-step-test/keep-mine-resolves-by-staying-at-the-pin
    @covered-by-test faraday.cells-surface-step-test/take-new-resolves-by-checking-out-the-new-default
    @covered-by-test faraday.cells-surface-step-test/an-invalid-resolution-is-refused
    @covered-by-test faraday.cells-surface-step-test/the-install-enable-check-update-update-round-trip
  Scenario: install enable check-update and update round-trip
    Given the cells tab in the console
    When a cell is installed enabled checked and updated
    Then the Default-updated compare flow resolves Keep mine or Take new
