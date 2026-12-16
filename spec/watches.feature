@covered-by-writ faraday.watches-spec
Feature: watches — scheduled triggers with gates
  A watch (dirge's "vigil", in faraday's language) is a manifest + a bus
  subscription + a gate. Spec-first: triangulated to a writ spec before code
  lands, so the watch manifest and gate-decision graphs are solid data
  structures. Steps are pending stubs until the slice's code lands.

  @covered-by-writ faraday.watches-spec
  Scenario: a watch manifest is a solid data structure
    Given a watch manifest with a timer trigger
    When the watch gate chooses to fire or sleep
    Then the watch runs one bounded observe

  @covered-by-writ faraday.watches-spec
  Scenario: a timer trigger fires :watch/fired on cadence
    Given a watch manifest with a timer trigger
    When the timer fires watch-fired
    Then the watch gate chooses to fire or sleep

  @covered-by-writ faraday.watches-spec
  Scenario: a bus or file trigger fires the watch
    Given a watch manifest with a timer trigger
    When the timer fires watch-fired
    Then the watch runs one bounded observe

  @covered-by-writ faraday.watches-spec
  Scenario: a failed gate sleeps without spending a turn
    Given a watch manifest with a timer trigger
    When the watch gate chooses to fire or sleep
    Then the chain enqueues to the next watch

  @covered-by-writ faraday.watches-spec
  Scenario: observe runs one bounded workflow or chat turn
    Given a watch manifest with a timer trigger
    When the watch gate chooses to fire or sleep
    Then the watch runs one bounded observe
    And the chain enqueues to the next watch

  @covered-by-writ faraday.watches-spec
  Scenario: chaining enqueues to the next watch on :observed
    Given a watch manifest with a timer trigger
    When the timer fires watch-fired
    Then the chain enqueues to the next watch
