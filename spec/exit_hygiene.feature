@covered-by faraday.harness.exit-log
Feature: Quit and exit hygiene
  The chat's quit path drains a running turn before the stores close and the
  agent pool shuts down, a tool batch whose submission the closed pool rejects
  stops the turn instead of faulting it, and every faraday process that reaches
  teardown leaves its reason in the exit log. These pin the two Dec-15
  jolt-libretro deaths: the quit race that crashed a busy session with a
  RejectedExecutionException, and the silent death that left no reason at all.

    @covered-by faraday.harness.app/chat-session
  Scenario: quitting mid-turn drains the turn before the pool shuts down
    Given a chat session whose tool waits to be released
    When I send go and the turn reaches the waiting tool
    And the session drains while the tool is still blocked
    Then releasing the tool lets the drain finish with the turn stopped
    And the session is no longer busy

    @covered-by faraday.harness.turn/run-batch
  Scenario: a tool batch rejected by the closed pool stops the turn, not crashes it
    Given a tool batch runner
    When the executor rejects the submission with a RejectedExecutionException
    Then the batch comes back as an interrupted tool result
    And the error names the process exiting

    @covered-by faraday.harness.turn/run-batch
  Scenario: an ordinary batch still runs every tool and keeps transcript order
    Given a tool batch runner
    When the executor runs the submissions
    Then the batch comes back with one ok tool result per item, in order

    @covered-by faraday.harness.exit-log/log-exit!
  Scenario: an exit reason is recorded with epoch, pid, command and reason
    Given a fresh exit log
    When the process logs exit reason chat quit
    Then the exit log's last line carries the epoch, pid, command and reason
