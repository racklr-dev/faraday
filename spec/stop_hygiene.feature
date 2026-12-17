@covered-by faraday.harness.app/chat-session
@covered-by faraday.harness.status/status-phase
Feature: Stop hygiene — a stopped chat shuts down gracefully and never spins
  Stopping a running chat (ctrl-c / quit) must drain the turn within its budget
  and stop it at the next step boundary, and the busy indicator must degrade to
  a stable "working…" label instead of a faulting render that re-fires every
  tick. These pin the Dec-16 "huge CPU on stop" report: the drain finishes with
  the turn stopped, and the status derivation stays pure and total.

    @covered-by faraday.harness.app/chat-session
  Scenario: stopping mid-turn drains the turn and leaves it stopped
    Given a chat session whose tool waits to be released
    When I send go and the turn reaches the waiting tool
    And the session drains while the tool is still blocked
    Then releasing the tool lets the drain finish with the turn stopped
    And the session is no longer busy

    @covered-by faraday.harness.chat/cmd-chat
  Scenario: a signal drains the live turn before the process dies
    Given a chat session whose tool waits to be released
    When I send go and the turn reaches the waiting tool
    And a shutdown hook drains the session on the signal
    Then releasing the tool lets the drain finish with the turn stopped
    And the session is no longer busy

    @covered-by faraday.harness.views/board-view
  Scenario: a nil status column does not fault the board render
    Given board rows carrying a nil status
    When I render the board view
    Then the render does not throw and the nil column is labelled ?

    @covered-by faraday.harness.status/status-phase
  Scenario: the busy indicator degrades to a stable label, not a fault loop
    Given a render state with only a user message
    When I derive the status phase
    Then the status phase is "working…"
