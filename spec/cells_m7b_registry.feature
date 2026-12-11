# racklr: nc-98DE (normal) | epic nc-BE33 faraday cells
# M7b: triangulate the cell registry - writ spec + cells_registry.feature
# The registry shipped with deftests only. Close the gap: writ spec for the pure seams (manifest validation, check predicates, index validation, slug/cache paths - extract any impure fn sitting beside them into its own ns), spec/cells_registry.feature with covered-by tags, step defs in harness/src/faraday/bdd/steps.clj. Accept: make spec and make check and make test green with the registry's laws covered.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.cells.registry.

@covered-by faraday.cells.registry
Feature: M7b: triangulate the cell registry - writ spec + cells_registry.feature

    @covered-by faraday.cells.registry/laws
  Scenario: the registry's pure seams are pinned by laws
    Given the cell registry's pure seams
    When a manifest is validated and a slug is built
    Then the writ laws hold over generated manifests and slugs
