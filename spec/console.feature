@stub (TUI rendering; covered by tui_*_test.clj, not the spec)
Feature: Console (the terminal TUI)
  The dashboard renders the fleet/board state in the terminal. These are
  rendering behaviors over a live terminal, not pure seams, so they are
  covered by the TUI tests (tui_*_test.clj) rather than the spec — pending
  until a headless TUI assertion harness exists.

  Scenario: the chat surface shows the transcript
    Given a fresh policy context
    Then the chat surface shows the transcript

  Scenario: the dashboard shows the board
    Given a fresh policy context
    Then the dashboard shows the board
