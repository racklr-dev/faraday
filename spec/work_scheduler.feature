@covered-by-writ faraday.work-scheduler-spec
Feature: work scheduler — inbox/outbox message routing over the bus
  The message-routing seam so a small model can route IO to other workflows.
  Spec-first: every scenario is triangulated to a writ spec (covered-by-writ)
  before code lands, so the message/inbox graphs are solid, formally-checked
  data structures. Steps are pending stubs until the slice's code lands.

  @covered-by-writ faraday.work-scheduler-spec
  Scenario: a durable inbox queue lives in harness.db
    Given the inbox holds a pending message
    When the workflow wakes and drains the inbox
    Then the message folds into the run input
    And the bus bridge stores it durably

  @covered-by-writ faraday.work-scheduler-spec
  Scenario: the bus bridges :inbox/enqueue into the durable inbox
    Given the inbox holds a pending message
    When the bus receives inbox-enqueue
    Then the bus bridge stores it durably
    And the message folds into the run input

  @covered-by-writ faraday.work-scheduler-spec
  Scenario: the message shape is a writ-checked data structure
    Given the inbox holds a pending message
    When the workflow wakes and drains the inbox
    Then the message folds into the run input

  @covered-by-writ faraday.work-scheduler-spec
  Scenario: the wake path drains the inbox before a run
    Given the inbox holds a pending message
    When the workflow wakes and drains the inbox
    Then the message folds into the run input
    And the bus bridge stores it durably

  @covered-by-writ faraday.work-scheduler-spec
  Scenario: a pause never loses a message
    Given the inbox holds a pending message
    When the workflow wakes and drains the inbox
    Then a pause never loses the message

  @covered-by-writ faraday.work-scheduler-spec
  Scenario: coalescing keys identical messages
    Given the inbox holds a pending message
    When the workflow wakes and drains the inbox
    Then the bus bridge stores it durably
    And a pause never loses the message
