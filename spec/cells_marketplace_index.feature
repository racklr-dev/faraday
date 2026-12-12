# racklr: nc-2AB2 (high) | epic nc-BE33 faraday cells
# marketplace repo: racklr-dev/faraday-marketplace seed index
# Scaffold the operator-owned index repo (decision 12): cells.edn format-1 cells list + README (entry schema, how to publish) + one example entry; register as a source (hub add-source). Accept: hub browse lists the seed entries; check-update runs clean.
#
# GREEN: the seed index lives in faraday.cells.marketplace (seed-index,
# seed-index-text, seed-names, seed-valid? - pure, writ-proven by
# faraday.cells-marketplace-spec). The repo racklr-dev/faraday-marketplace
# ships it as cells.edn (with the README: entry schema, how to publish); the
# seed entry - hello, racklr-dev/faraday-cell-hello - is a real installable
# cell. The steps write the seed to a temp source in a temp hub home and
# assert through the real faraday.cells.hub; the install->check-update->bump-
# >update round-trip over a local git repo, and the malformed-index degrade,
# are proved by the tagged deftests (make test).

@covered-by faraday.cells.marketplace
Feature: marketplace repo: racklr-dev/faraday-marketplace seed index

    @covered-by faraday.cells.marketplace/browse
    @covered-by-writ faraday.cells-marketplace-spec
    @covered-by-test faraday.cells-marketplace-step-test/seed-index-passes-the-gate
    @covered-by-test faraday.cells-marketplace-step-test/browse-lists-the-seed-entries
    @covered-by-test faraday.cells-marketplace-step-test/malformed-index-is-dropped-not-crashing
  Scenario: hub browse lists the seed entries
    Given the faraday-marketplace seed index
    When hub browse runs against the index
    Then the seed entries are listed

    @covered-by faraday.cells.marketplace/check-update
    @covered-by-writ faraday.cells-marketplace-spec
    @covered-by-test faraday.cells-marketplace-step-test/check-update-runs-clean-on-an-empty-store
    @covered-by-test faraday.cells-marketplace-step-test/install-and-update-round-trip
  Scenario: check-update runs clean
    Given the seed index registered as a source
    When check-update runs
    Then it completes clean
