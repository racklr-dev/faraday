@covered-by faraday.harness.pty
@covered-by faraday.harness.ansi
Feature: The PTY seam (headless terminal)
  A child process on a pseudo-terminal (jolt.pty's primary/secondary pair) can
  be driven without a real TTY: read the primary for the child's screen bytes,
  and strip ANSI CSI escapes to see the plain text.

    @covered-by faraday.harness.ansi/strip-ansi
    @covered-by-writ faraday.ansi-spec
    @covered-by-test faraday.pty-test/strip-ansi-removes-csi
  Scenario: strip-ansi removes CSI escapes
    Given a fresh policy context
    Then strip-ansi leaves plain text unchanged
    And strip-ansi removes a color code

    @covered-by faraday.harness.pty/spawn!
    @covered-by-test faraday.pty-test/spawn-echo-round-trips-through-the-primary
  Scenario: a child on the primary/secondary pair round-trips its output
    Given a fresh policy context
    When a child echoes a marker on the pty
    Then the primary reads the marker
