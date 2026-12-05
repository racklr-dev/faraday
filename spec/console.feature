@covered-by faraday.harness.app
@covered-by faraday.console.views.glimmer
Feature: Console (the terminal TUI)
  The chat surface and the dashboard render their state in the terminal. These
  are rendering behaviors, but glimmer-tui renders to an in-memory buffer
  screen, so they are spec-able headlessly: mount the component and assert the
  widget tree.

    @covered-by faraday.harness.app/chat-app
  Scenario: the chat surface shows the transcript
    Given a fresh policy context
    Then the chat surface shows the transcript

    @covered-by faraday.console.views.glimmer/app
  Scenario: the dashboard shows the board
    Given a fresh policy context
    Then the dashboard shows the board
