# racklr: nc-2859 (high) | epic nc-B9BC faraday/console port
# M2: navigation - typed route table, sessions, tab bar, deep links
# One typed Route union (dsh model) over the tabs - chats, runs, sandboxes, cells, board, settings - rendered as a tab bar, sessionStorage route memory, deep links restorable; sessions.clj port. Accept: every route typed + handler-tested; tab bar renders from the table; a deep link restores its tab.
#
# TRIANGULATED: the typed route table + deep-link policy live in the
# faraday.board.routes leaf — the harness classpath can reach it, while the
# console only adapts Ring requests onto it (faraday.console.routes); writ spec
# faraday.console-routes-spec; deftest faraday.harness.console-routes-test; the
# handler-level proof (the tab bar renders from the table, a deep link seeds the
# page's $view) is console/test/faraday/{tabs,handler}_test.clj (make test).

@covered-by faraday.console.routes faraday.board.routes faraday.board.views.glimmer
Feature: M2: navigation - typed route table, sessions, tab bar, deep links

    @covered-by faraday.board.routes/resolve-route
    @covered-by-writ faraday.console-routes-spec
    @covered-by-test faraday.harness.console-routes-test/every-route-page-maps-to-a-view
  Scenario: every route resolves to a typed entry
    Given the typed route table
    When a route string is resolved
    Then it maps to a typed entry covering chats runs sandboxes cells board and settings

    @covered-by faraday.board.routes/deep-link
    @covered-by-writ faraday.console-routes-spec
    @covered-by-test faraday.harness.console-routes-test/deep-link-restores-its-tab
  Scenario: a deep link restores its tab
    Given a sessionStorage route memory
    When a deep link for a tab is opened
    Then the matching tab is restored and active
