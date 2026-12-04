@covered-by faraday.memory
Feature: Memory (two-tier facts, the cells)
  Facts are stored salient (inline, rides every request) or demoted to a
  breadcrumb (out-of-line index); the agent reads what matters and the harness
  recalls the rest on demand.

  Scenario: a noted fact is salient and reads back
    Given a fresh policy context
    Given a memory at a temporary path
    When I note egress is default-deny as egress
    Then the salient facts include egress as egress is default-deny

  Scenario: demoting a fact moves it out of the salient set
    Given a fresh policy context
    Given a memory at a temporary path
    When I note egress is default-deny as egress
    When I demote egress
    Then the salient facts no longer include egress

  Scenario: promoting a demoted fact restores it
    Given a fresh policy context
    Given a memory at a temporary path
    When I note egress is default-deny as egress
    When I demote egress
    When I promote egress
    Then the salient facts include egress as egress is default-deny
