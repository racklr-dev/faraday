@covered-by faraday.memo
Feature: Memo (content-addressed store)
  A value stores under its content hash, so identical values deduplicate to
  one key and round-trip back intact.

  Scenario: storing a value round-trips it back
    Given a fresh policy context
    Given a memo at a temporary path
    When I store the value {:fact "egress is default-deny"}
    Then the memo holds the value {:fact "egress is default-deny"}
    And the memo contains the key

  Scenario: storing the same value twice is idempotent
    Given a fresh policy context
    Given a memo at a temporary path
    When I store the value {:fact "egress is default-deny"}
    And I store it again
    Then storing it again returns the same key
