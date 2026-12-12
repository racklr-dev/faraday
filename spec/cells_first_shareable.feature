# racklr: nc-ADBB (high) | epic nc-BE33 faraday cells
# first shareable cell: extract one from the harness
# Pick one harness subsystem that ports cleanly as a cell (candidates: taskboard, slopfuge integration) and extract it into a cell repo with a faraday/cell manifest, published to the marketplace index at a pinned sha. Accept: a fresh store installs it from the index and the loader registers its tools. The cell carries its own test/ + feature file driving its provides.
#
# GREEN: faraday.harness.taskboard's pure core is extracted as the taskboard
# cell (racklr-dev/faraday-cell-taskboard, pinned in the marketplace seed).
# The canonical source lives in faraday.cells.shareable (manifest, the repo's
# exact file texts, the pinned entry - all pure, writ-proven by
# faraday.cells-shareable-spec); the repo is generated from repo-files, so code
# and repo never drift. The steps build a temp git repo from repo-files, pin a
# temp index at that commit, install through the real faraday.cells.hub into a
# fresh temp store, and boot the real faraday.cells.loader - the cell's tools
# land in the runtime and in the real list_tools catalog. The tagged deftests
# are cells/test/faraday/cells_shareable_step_test.clj (make test).

@covered-by faraday.cells.shareable
Feature: first shareable cell: extract one from the harness

    @covered-by faraday.cells.shareable/install
    @covered-by-writ faraday.cells-shareable-spec
    @covered-by-test faraday.cells-shareable-step-test/entry-passes-the-gate-and-pins-the-published-repo
    @covered-by-test faraday.cells-shareable-step-test/deps-text-round-trips-to-the-manifest
    @covered-by-test faraday.cells-shareable-step-test/fresh-store-installs-the-cell-from-the-index
    @covered-by-test faraday.cells-shareable-step-test/the-loader-registers-the-cell-tools
    @covered-by-test faraday.cells-shareable-step-test/the-cell-travels-with-its-own-tests
  Scenario: a fresh store installs the cell and the loader registers its tools
    Given the extracted cell published at a pinned sha
    When a fresh store installs it from the index
    Then the loader registers the cell's tools
