@covered-by faraday.harness.shutdown
Feature: The gateway is a separate process, so the chat exits cleanly
  The web gateway is served by a standalone `faraday serve` process (systemd-
  managed); the chat TUI owns only its board sampler. On exit it stops every
  resource it started, so no non-daemon thread keeps the process alive after
  "bye".

    @covered-by faraday.harness.shutdown/leaked
    @covered-by-writ faraday.shutdown-spec
    @covered-by-test faraday.shutdown-test/clean-exit-leaks-nothing
  Scenario: stopping the sampler leaves no leaked resource
    Given a fresh policy context
    Then stopping every started resource leaks nothing

    @covered-by faraday.harness.shutdown/leaked
    @covered-by-writ faraday.shutdown-spec
    @covered-by-test faraday.shutdown-test/unstopped-resource-is-a-leak
  Scenario: a started resource that is not stopped leaks
    Given a fresh policy context
    Then an unstopped resource is a leak
