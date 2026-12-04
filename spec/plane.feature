@covered-by faraday.core
Feature: The plane gate — Cedar authorization + admission budget
  A plane is one gate that authorizes a sandbox run with the Cedar policy
  engine and only then admits it under a resource budget. gate decides with
  cedar, then acquires a budget permit; release returns the permit; a deny
  surfaces as :policy-deny, over-budget or timeout as :admission-denied, and
  a closed plane as :plane-closed.

    @covered-by faraday.core/new-plane
    @covered-by-test faraday.plane-test/new-plane-returns-an-open-gate
  Scenario: a permit-all plane opens with a cedar authorizer
    Given a plane with budget cpu 2 mem 1024 and a permit-all policy
    Then the plane is an open gate

    @covered-by faraday.core/gate
    @covered-by faraday.core/release
    @covered-by-writ faraday.core-request-spec
    @covered-by-test faraday.plane-test/permit-all-gate-admits-charges-and-releases
  Scenario: a permit-all gate admits, charges, and releases the budget
    Given a plane with budget cpu 2 mem 1024 and a permit-all policy
    When alice gates a cpu 1 request
    Then the gate decides allow
    And the grant is granted
    And the plane used cpu 1 mem 512
    When the permit is released
    Then the release is released
    And the plane used cpu 0 mem 0

    @covered-by faraday.core/gate
    @covered-by-writ faraday.core-request-spec
    @covered-by-test faraday.plane-test/scoped-policy-decides-by-principal-identity
  Scenario: a scoped policy decides by principal identity
    Given a plane with budget cpu 2 mem 1024 permitting only alice
    When alice gates a cpu 1 request
    Then the gate decides allow
    When bob gates a cpu 1 request
    Then the gate is denied with policy-deny

    @covered-by faraday.core/gate
    @covered-by-test faraday.plane-test/budget-still-binds-after-policy
  Scenario: the budget still binds after the policy allows
    Given a plane with budget cpu 1 mem 512 and a permit-all policy
    When alice gates a cpu 1 request
    Then the gate decides allow
    When eve gates a cpu 1 request with a timeout
    Then the gate is denied with admission-denied

    @covered-by faraday.core/close!
    @covered-by-test faraday.plane-test/close-is-idempotent-and-gates-the-plane
  Scenario: closing the plane is idempotent and gates it shut
    Given a plane with budget cpu 2 mem 1024 and a permit-all policy
    When the plane is closed
    Then closing returns nil
    When alice gates a cpu 1 request
    Then the gate throws plane-closed
