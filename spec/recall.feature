@covered-by faraday.harness.recall
Feature: Session recall (search the ledger, compaction-immune)
  The agent can re-open anything from the durable ledger, including entries a
  compaction folded away, by keyword search or by expanding a summary's #N
  reference.

    @covered-by faraday.harness.recall/session-recall
  Scenario: a keyword search finds a matching entry
    Given a session with the entries
    When I recall egress
    Then the recall matches the default-deny entry

    @covered-by faraday.harness.recall/session-recall
  Scenario: expanding a reference returns the entry at that index
    Given a session with the entries
    When I expand reference #2
    Then the entry default-deny is returned
