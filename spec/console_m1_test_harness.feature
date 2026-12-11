# racklr: nc-0D6B (normal) | epic nc-B9BC faraday/console port
# M1: console test harness + door checks + tab-id/CSRF seeding
# Stand up the console's hermetic test harness (handler-level, no browser), door checks (auth on every route), and tab-id/CSRF seeding for sessions. Accept: make test runs the console suite; door checks reject unauthenticated requests.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.handler.

@covered-by faraday.console.handler
Feature: M1: console test harness + door checks + tab-id/CSRF seeding

    @covered-by faraday.console.handler/door-check
  Scenario: an unauthenticated request is rejected by the door check
    Given a console handler with no session seeded
    When a request arrives at a protected route
    Then the door check rejects it before the handler runs

    @covered-by faraday.console.handler/seed-session
  Scenario: tab-id and CSRF tokens are seeded for a session
    Given a fresh console session
    When the test harness seeds the session
    Then a tab-id and a CSRF token are present and stable
