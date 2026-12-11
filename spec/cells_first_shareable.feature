# racklr: nc-ADBB (high) | epic nc-BE33 faraday cells
# first shareable cell: extract one from the harness
# Pick one harness subsystem that ports cleanly as a cell (candidates: taskboard, slopfuge integration) and extract it into a cell repo with a faraday/cell manifest, published to the marketplace index at a pinned sha. Accept: a fresh store installs it from the index and the loader registers its tools. The cell carries its own test/ + feature file driving its provides.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.cells.shareable.

@covered-by faraday.cells.shareable
Feature: first shareable cell: extract one from the harness

    @covered-by faraday.cells.shareable/install
  Scenario: a fresh store installs the cell and the loader registers its tools
    Given the extracted cell published at a pinned sha
    When a fresh store installs it from the index
    Then the loader registers the cell's tools
