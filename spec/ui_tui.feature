@ui
Feature: faraday chat TUI on a live pty
  The chat TUI is driven for real through jolt-ui-test's pty adapter: the
  process runs on a pseudo-terminal, the byte stream feeds the screen model,
  and the steps read the char grid, type into the composer, and compare a
  full frame against a golden. This is the pixel-perfect tier for the TUI:
  the golden is the exact 24x80 frame text.

  Scenario: Chat boots and stays up
    Given faraday chat is running in a pty
    Then the screen shows "faraday"
    And faraday chat is still running

  Scenario: Typing reaches the composer
    Given faraday chat is running in a pty
    When I type "hello"
    And faraday chat is still running

  Scenario: The boot banner matches the golden
    Given faraday chat is running in a pty
    Then the banner frame matches golden "tui_boot.txt"

  Scenario: The chat pty is torn down
    Given faraday chat is running in a pty
    Then the chat pty is torn down

  Scenario: A prompt drives the running chat
    Given faraday chat is running in a pty
    When I type "ping the loop"
    And faraday chat is still running

  Scenario: A mocked model session replays end to end
    Given a mocked model server replays "mock_model.edn"
    And faraday chat runs against the mocked model
    Then a curl to the stub returns the canned SSE

  Scenario: A longer scripted stream replays in order
    Given a mocked model server replays "mock_model_multiturn.edn"
    Then the stub replays the scripted stream in order
