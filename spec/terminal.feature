@covered-by faraday.harness.terminal
Feature: Terminal notifications - one glance at the end of a turn
  A long agent turn is invisible unless the operator watches the screen. The
  terminal-protocol surface (glimmer-tui.terminal) raises desktop notifications;
  faraday decides WHICH events earn one: the answer or the fault, never the
  play-by-play. The decision is pure; the host IO is an injected seam.

    @covered-by faraday.harness.terminal/notify-text
  Scenario: a completion notifies with the answer
    Given a completion event with text "the fix is in file.clj"
    When I take the notification text
    Then the notification text is "the fix is in file.clj"

    @covered-by faraday.harness.terminal/notify-text
  Scenario: an error notifies naming the fault
    Given an error event with message "turn stopped: sandbox refused"
    When I take the notification text
    Then the notification text is "turn stopped: sandbox refused"

    @covered-by faraday.harness.terminal/notify-text
  Scenario: a delta never notifies
    Given a text-chunk event with text "partial output"
    When I take the notification text
    Then the notification text is nothing

    @covered-by faraday.harness.terminal/notify-text
  Scenario: a tool call never notifies
    Given a tool-call event for run_shell
    When I take the notification text
    Then the notification text is nothing

    @covered-by faraday.harness.terminal/notify-title
  Scenario: the title distinguishes an answer from a fault
    Given a completion event with text "done"
    When I take the notification title
    Then the notification title is "faraday: answer ready"
    Given an error event with message "boom"
    When I take the notification title
    Then the notification title is "faraday: turn failed"

    @covered-by faraday.harness.terminal/notify-event!
  Scenario: the seam fires for a completion and stays silent for a delta
    Given a fake notification seam
    When a completion event with text "the fix is in" arrives at the seam
    Then the seam received "faraday: answer ready" and "the fix is in"
    Given a fake notification seam
    When a text-chunk event with text "delta" arrives at the seam
    Then the seam received nothing
