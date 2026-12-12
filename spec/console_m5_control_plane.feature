# racklr: nc-6973 (normal) | epic nc-B9BC faraday/console port
# M5: control-plane expansion
# Expand the console's control-plane surface beyond chat: runs board, sandbox list/stats, settings - the read endpoints the web app needs. Accept: each surface handler-tested against the harness fns.
#
# GREEN: the control-plane leaf (faraday.board.control-plane) shapes the three
# read surfaces - runs, sandboxes, settings - off the board's live model, and
# the console adapter (faraday.console.control-plane) serves them at
# /api/runs, /api/sandboxes, /api/settings as EDN (the /api/ namespace keeps
# them clear of the tab paths, which dispatch-uri folds to the page). The
# steps drive the pure leaf on the harness classpath (where faraday.console
# does not resolve after M0); the handler-level proof is
# console/test/faraday/control_plane_test.clj (make test).

@covered-by faraday.console.control-plane faraday.board.control-plane
Feature: M5: control-plane expansion

    @covered-by faraday.board.control-plane/surface
    @covered-by-writ faraday.console-control-plane-spec
    @covered-by-test faraday.harness.console-control-plane-test/surfaces-shape-the-three-reads
    @covered-by-test faraday.harness.console-control-plane-test/surfaces-are-total-on-stray-inputs
  Scenario: the runs board sandbox list and settings are exposed
    Given the control-plane surface
    When the runs sandboxes and settings endpoints are read
    Then each returns the harness data the web app needs
