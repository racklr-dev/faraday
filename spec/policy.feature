@covered-by faraday.policy
Feature: Execution policy (the verified self-improvement seam)
  The agent steers compaction and output shaping through loop-free EDN
  policies; a verifier proves each policy satisfies the baseline rules before
  it loads, and a rejected policy falls back to the known-good default.

  Scenario: the default policy reproduces today's compaction trigger
    Given a fresh policy context
    Given a transcript of 10 entries and 80 tokens at window 100 and trigger 0.75
    Then compaction should trigger

  Scenario: below the trigger, compaction does not trigger
    Given a fresh policy context
    Given a transcript of 10 entries and 70 tokens at window 100 and trigger 0.75
    Then compaction should not trigger

  Scenario: a policy that never compacts is rejected and falls back
    Given a fresh policy context
    Given a policy that never compacts
    When the policy is loaded
    Then the policy is rejected
    And the policy is rejected for the compact-before-overflow rule
    And the default policy is used

  Scenario: a policy that compacts at the trigger is accepted
    Given a fresh policy context
    Given a policy that compacts at the trigger
    When the policy is loaded
    Then the policy is accepted

  Scenario: a policy that prunes everything violates evidence retention
    Given a fresh policy context
    Given a policy that prunes everything
    When the policy is loaded
    Then the policy is rejected
    And the policy is rejected for the never-prune-non-tool rule

  Scenario: the verifier returns a concrete counterexample
    Given a fresh policy context
    Given a policy that never compacts
    When the policy is loaded
    Then the policy is rejected
    And the counterexample names the compact-before-overflow rule and the false value
