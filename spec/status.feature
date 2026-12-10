@covered-by faraday.harness.status
Feature: The status line shows what the agent is doing
  The busy indicator said a vague 'working'. It now names the concrete
  activity: thinking while the model reasons, else the live tool's verb +
  target (reading X / editing X / running X). Redirecting the agent is not a
  new command - the operator steers by typing while the agent works (which
  interrupts the turn and stages the message) or presses esc; a separate
  /interrupt would add nothing over those.

    @covered-by faraday.harness.status/tool-phase
  Scenario: a tool call reads as a concrete verb and target
    Given a read_file tool call for "harness/turn.clj"
    When I derive the tool phase
    Then the phase is "reading harness/turn.clj…"

    @covered-by faraday.harness.status/tool-phase
  Scenario: run_shell reads as running its command
    Given a run_shell tool call for ["ls" "-la"]
    When I derive the tool phase
    Then the phase is "running ls…"

    @covered-by faraday.harness.status/status-phase
  Scenario: a live thinking stream outranks the last tool
    Given a render state thinking "reasoning…" after a read_file of "x.clj"
    When I derive the status phase
    Then the status phase is "thinking…"

    @covered-by faraday.harness.status/status-phase
  Scenario: with no thinking the last tool-call is the phase
    Given a render state with no thinking and a last tool-call edit_file of "config.clj"
    When I derive the status phase
    Then the status phase is "editing config.clj…"

    @covered-by faraday.harness.status/status-phase
  Scenario: no tool calls yet is working
    Given a render state with only a user message
    When I derive the status phase
    Then the status phase is "working…"

    @covered-by faraday.harness.status/status-phase
  Scenario: a streaming answer reads as writing, not thinking
    Given a render state answering "Hi there" with no thinking
    When I derive the status phase
    Then the status phase is "writing…"
