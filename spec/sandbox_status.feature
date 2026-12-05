@covered-by jolt.sandbox.status
Feature: sandbox status surfaces the egress allow-list
  A warm sandbox's status must report its egress allow-list, so the agent sees
  allow-domains/allow-ports instead of nil (a dropped :egress made the agent
  read nil while the dnsmasq allow-list was actually live).

    @covered-by jolt.sandbox.status/status-map
    @covered-by-writ faraday.sandbox-status-spec
  Scenario: a warm sandbox reports its egress allow-list
    Given a fresh policy context
    When I build the status map for a warm VM with egress github.com on ports 80 and 443
    Then the status includes the egress allow-list github.com on ports 80 and 443
