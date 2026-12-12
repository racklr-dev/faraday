# racklr: nc-C407 (normal) | epic nc-B9BC faraday/console port
# M6: checkpoints + export from the console
# Checkpoints and export reachable from the UI (session export, world checkpoint) - the UI face of the portability seams. Accept: an export action returns a bundle the tests can re-import.
#
# GREEN: the portability leaf (faraday.board.export) bundles a session - the
# durable identity and transcript in a versioned envelope - and checkpoints the
# world (the chat and composer stores), and re-imports/restores both total on
# stray input; the console adapter (faraday.console.export) serves them at
# /api/export/session and /api/export/checkpoint as EDN (the /api/ namespace
# keeps them clear of the tab paths). The steps drive the pure leaf on the
# harness classpath (where faraday.console does not resolve after M0); the
# handler-level proof - the bundle re-imported through the handler's own body -
# is console/test/faraday/export_test.clj (make test).

@covered-by faraday.console.export faraday.board.export
Feature: M6: checkpoints + export from the console

    @covered-by faraday.console.export/bundle faraday.board.export/session-bundle
    @covered-by-writ faraday.console-export-spec
    @covered-by-test faraday.harness.console-export-test/bundles-a-session-that-re-imports
    @covered-by-test faraday.harness.console-export-test/checkpoints-the-world-and-restores-it
  Scenario: an export action returns a re-importable bundle
    Given a session open in the console
    When an export action is triggered
    Then a bundle is returned that the tests can re-import
