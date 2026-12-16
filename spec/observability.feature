@covered-by-writ faraday.observability-spec
Feature: live workflow observability — console + TUI
  THE CAPSTONE: see the system run live — data types flowing, things moving,
  functions calling. The bus is already the event seam and otel already emits
  tool.* spans; this epic projects them into a live view. Spec-first:
  triangulated to a writ spec before code lands, so the event-projection graph
  is a solid data structure. Steps are pending stubs until the slice lands.

  @covered-by-writ faraday.observability-spec
  Scenario: bus events project into a live view model
    Given a running workflow emitting bus events
    When the live projection streams the events
    Then the console shows data types flowing

  @covered-by-writ faraday.observability-spec
  Scenario: the console shows a live workflow view
    Given a running workflow emitting bus events
    When the live projection streams the events
    Then the console shows data types flowing
    And the TUI shows things moving

  @covered-by-writ faraday.observability-spec
  Scenario: the TUI renders the same stream
    Given a running workflow emitting bus events
    When the live projection streams the events
    Then the TUI shows things moving

  @covered-by-writ faraday.observability-spec
  Scenario: function calls are visible as they happen
    Given a running workflow emitting bus events
    When the live projection streams the events
    Then functions calling are visible

  @covered-by-writ faraday.observability-spec
  Scenario: data types flow between cells
    Given a running workflow emitting bus events
    When the live projection streams the events
    Then the console shows data types flowing
    And functions calling are visible
