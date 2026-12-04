@covered-by faraday.ledger
Feature: Ledger (durable transcript)
  The ledger is the durable, append-only transcript every subsystem reads
  back from: a message is assigned its next sequence, re-appending the same
  message id dedupes instead of duplicating, and history returns the messages
  in order with their content intact.

    @covered-by faraday.ledger/append!
  Scenario: appending a message assigns a sequence and is recoverable
    Given a fresh policy context
    Given a ledger at a temporary path
    When I append a message
    Then the message is assigned a sequence
    And the history has 1 entries
    And the history preserves the message content

    @covered-by faraday.ledger/append!
  Scenario: re-appending the same message id dedupes
    Given a fresh policy context
    Given a ledger at a temporary path
    When I append a message
    When I append the same message again
    Then the second append is deduped
    And the history has 1 entries
