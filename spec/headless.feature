@covered-by faraday.harness.headless
Feature: Headless agent turns — faraday's loop driven as data over a socket
  faraday's chat loop (run-turn! — the same one the TUI uses, convergence guards
  and turn trace included) can be driven headlessly with the real model and the
  real tool exec-router, with no terminal. The headless agent is first-class: a
  `faraday agent` CLI command, and a faraday.harness.headless/run-agent! that is
  evaluable over the jolt nREPL socket — the lisp-like way to drive a program
  over a socket. It shares the agentic system prompt (faraday.harness.prompt)
  with the TUI, so a headless run behaves like a chat.

    @covered-by faraday.harness.headless/route-tool
  Scenario: chat tools route to the right handler
    Given a chat tool name "read_file"
    When I resolve its route
    Then the route is :read-file
    Given a chat tool name "write_file"
    When I resolve its route
    Then the route is :write-file
    Given a chat tool name "edit_file"
    When I resolve its route
    Then the route is :edit-file
    Given a chat tool name "run_shell"
    When I resolve its route
    Then the route is :shell
    Given a chat tool name "board"
    When I resolve its route
    Then the route is :dispatch

    @covered-by faraday.harness.headless/task-prompt
  Scenario: a board task frames into a work order
    Given a board task with id "faraday-1", title "Do the thing", body "The body text."
    When I frame the work order
    Then the work order is "Work on board task faraday-1: Do the thing. The body text."

    @covered-by faraday.harness.headless/final-answer
  Scenario: the agent's last word comes from the turn's output
    Given a render state whose last assistant message is "the answer"
    And an empty action list
    When I extract the final answer
    Then the final answer is "the answer"
    Given a render state with no assistant message
    And an action list ending in a done "done-text"
    When I extract the final answer
    Then the final answer is "done-text"

    @covered-by faraday.harness.prompt/agentic-system
  Scenario: the headless run shares the TUI's agentic prompt
    Given the shared agentic system prompt
    Then it tells the agent to carry the work order out end-to-end with tools
    And it invites batching independent tool calls

    @covered-by faraday.harness.cli
  Scenario: agent is a registered faraday command
    Given the faraday command registry
    Then the command list includes agent
