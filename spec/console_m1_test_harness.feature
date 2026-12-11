# racklr: nc-0D6B (normal) | epic nc-B9BC faraday/console port
# M1: console test harness + door checks + tab-id/CSRF seeding
# Stand up the console's hermetic test harness (handler-level, no browser), door checks (auth on every route), and tab-id/CSRF seeding for sessions. Accept: make test runs the console suite; door checks reject unauthenticated requests.
#
# TRIANGULATED: the door's pure gate (seed-session, loopback-host?,
# door-decision) lives in the faraday.board.session leaf — the harness
# classpath can reach it, while the console only adapts Ring requests onto it
# (faraday.console.session/door-check, enforced by faraday.console.handler);
# writ spec faraday.console-session-spec; deftest
# faraday.harness.console-session-test; the handler-level proof (the door
# wired into the real handler, seeded sessions, 403 rejections) is
# console/test/faraday/handler_test.clj (make test).

@covered-by faraday.console.handler faraday.board.session
Feature: M1: console test harness + door checks + tab-id/CSRF seeding

    @covered-by faraday.console.session/door-check
    @covered-by-writ faraday.console-session-spec
    @covered-by-test faraday.harness.console-session-test/door-rejects-unauthenticated
  Scenario: an unauthenticated request is rejected by the door check
    Given a console handler with no session seeded
    When a request arrives at a protected route
    Then the door check rejects it before the handler runs

    @covered-by faraday.board.session/seed-session
    @covered-by-writ faraday.console-session-spec
    @covered-by-test faraday.harness.console-session-test/seed-session-is-stable
  Scenario: tab-id and CSRF tokens are seeded for a session
    Given a fresh console session
    When the test harness seeds the session
    Then a tab-id and a CSRF token are present and stable
