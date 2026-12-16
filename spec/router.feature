@covered-by-writ faraday.router-spec
Feature: router — a small model routing IO between workflows
  The router is itself a workflow (bounded, gated, resumable): observe the
  outbox -> decide -> enqueue. Rule-first: deterministic routing fires before
  the cheap model. Spec-first: triangulated to a writ spec before code lands,
  so the routing-decision graph is a solid data structure. Steps are pending
  stubs until the slice's code lands.

  @covered-by-writ faraday.router-spec
  Scenario: the router applies a rule first
    Given the outbox holds a finished-run message
    When the router decides
    Then the router applies a rule first
    And the message is writ-checked before enqueue

  @covered-by-writ faraday.router-spec
  Scenario: a :retry outcome re-arms the same workflow
    Given the outbox holds a finished-run message
    When the router decides
    Then the router applies a rule first

  @covered-by-writ faraday.router-spec
  Scenario: a :done with :allow-more enqueues a follow-up
    Given the outbox holds a finished-run message
    When the router decides
    Then the message is writ-checked before enqueue

  @covered-by-writ faraday.router-spec
  Scenario: a malformed message is refused, never enqueued
    Given the outbox holds a finished-run message
    When the router decides
    Then a malformed message is refused
    And the message is writ-checked before enqueue

  @covered-by-writ faraday.router-spec
  Scenario: the router prefers rewarded loop traits
    Given the outbox holds a finished-run message
    When the router decides
    Then the router applies a rule first
