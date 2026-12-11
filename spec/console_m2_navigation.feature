# racklr: nc-2859 (high) | epic nc-B9BC faraday/console port
# M2: navigation - typed route table, sessions, tab bar, deep links
# One typed Route union (dsh model) over the tabs - chats, runs, sandboxes, cells, board, settings - rendered as a tab bar, sessionStorage route memory, deep links restorable; sessions.clj port. Accept: every route typed + handler-tested; tab bar renders from the table; a deep link restores its tab.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.routes.

@covered-by faraday.console.routes
Feature: M2: navigation - typed route table, sessions, tab bar, deep links

    @covered-by faraday.console.routes/resolve
  Scenario: every route resolves to a typed entry
    Given the typed route table
    When a route string is resolved
    Then it maps to a typed entry covering chats runs sandboxes cells board and settings

    @covered-by faraday.console.routes/deep-link
  Scenario: a deep link restores its tab
    Given a sessionStorage route memory
    When a deep link for a tab is opened
    Then the matching tab is restored and active
