# racklr: nc-98DE (normal) | epic nc-BE33 faraday cells
# M7b: triangulate the cell registry - writ spec + cells_registry.feature
# The registry shipped with deftests only. Close the gap: writ spec for the pure seams (manifest validation, check predicates, index validation, slug/cache paths - extract any impure fn sitting beside them into its own ns), spec/cells_registry.feature with covered-by tags, step defs in harness/src/faraday/bdd/steps.clj. Accept: make spec and make check and make test green with the registry's laws covered.
#
# GREEN: the pure seams live in faraday.cells.registry (manifest problems,
# index problems, slug/cache naming, hook and install-option predicates, the
# update decision - all total), and the impure registry leans on them:
# faraday.cells validate-manifest! throws over manifest-problems,
# faraday.cells.hub validate-index!/cache-file/update-decision over the same
# seams, faraday.cells.install no-hooks!/install!'s option check over them. The
# steps drive the pure seams on the harness classpath; the laws are
# writ-proven by faraday.cells-registry-spec; the tagged deftests are
# harness/test/faraday/harness/cells_registry_test.clj; the impure side's proofs
# are cells/test/faraday/cells_test.clj (make test).

@covered-by faraday.cells.registry
Feature: M7b: triangulate the cell registry - writ spec + cells_registry.feature

    @covered-by faraday.cells.registry/laws
    @covered-by-writ faraday.cells-registry-spec
    @covered-by-test faraday.harness.cells-registry-test/manifests-and-indexes-validate-total
    @covered-by-test faraday.harness.cells-registry-test/slugs-hooks-and-update-decisions-are-safe
  Scenario: the registry's pure seams are pinned by laws
    Given the cell registry's pure seams
    When a manifest is validated and a slug is built
    Then the writ laws hold over generated manifests and slugs
