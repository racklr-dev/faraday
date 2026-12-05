@covered-by faraday.harness.boot-heal
Feature: Sandbox boot self-heal
  A failed sandbox boot should recover the boot environment and surface the
  real cause, not hang silently or throw a bare wrapper error. The runner
  redirects its output to ~/.cache/faraday/boot.log, so the boot-log parent
  directory must exist before spawn, and a failed boot's cause lives in that
  log's tail.

    @covered-by faraday.harness.boot-heal/ensure-boot-log-dir!
  Scenario: a removed boot-log directory is recreated before boot
    Given a fresh policy context
    Given a boot-log path whose directory is removed
    When faraday heals the boot environment
    Then the boot-log directory exists

    @covered-by faraday.harness.boot-heal/boot-log-tail
  Scenario: a failed boot surfaces the real cause from the boot log
    Given a fresh policy context
    Given a boot log containing a prlimit error
    When faraday tails the boot log
    Then the tail names the prlimit failure

    @covered-by faraday.harness.boot-heal/boot-log-tail
  Scenario: an absent boot log yields no tail
    Given a fresh policy context
    Given a boot-log path that does not exist
    When faraday tails the boot log
    Then the boot-log tail is empty
