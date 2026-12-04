@covered-by faraday.contracts
Feature: Contracts (the SPEC.md shapes)
  Every wire shape is a declared contract: a valid object decodes cleanly, a
  malformed one is a refusal that names the first bad member, so a caller can
  fail fast with a precise reason instead of a corrupt record.

    @covered-by faraday.contracts/valid?
  Scenario: a valid sandbox request decodes cleanly
    Given a fresh policy context
    Given a valid sandbox request
    Then the request is valid

    @covered-by faraday.contracts/decode
  Scenario: a request missing its argv is refused, naming the member
    Given a fresh policy context
    Given a sandbox request missing its argv
    Then the request is invalid
    When I decode the request
    Then it is a refusal naming ["argv"]
