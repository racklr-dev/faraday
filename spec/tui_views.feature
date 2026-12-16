Feature: TUI views render and respond
  As a faraday operator in the terminal TUI
  I want the non-chat tabs to render real data and respond to keys
  So that the TUI is as useful as the web console

  Scenario: the cells tab live-edits a cell
    Given faraday chat is running on a pty
    When I press f4
    Then the cells tab shows the cell list
    And the footer hints that enter live-edits the selected cell

  Scenario: the board tab renders kanban columns
    Given faraday chat is running on a pty
    When I press f6
    Then the board tab shows status columns, not a flat list

  Scenario: the workflows tab lists the default workflow
    Given faraday chat is running on a pty
    When I press f5
    Then the workflows tab lists burndown as a default workflow

  Scenario: ctrl+arrows move the cursor by word
    Given faraday chat is running on a pty
    When I press ctrl+left and ctrl+right in the composer
    Then the cursor moves by whole words, bash-style
    And the view does not change
