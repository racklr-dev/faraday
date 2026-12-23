Feature: webfetch is the sanctioned network-fetch tool
  Raw curl/wget/nc in run_shell is an unguarded egress primitive: no
  allow-list, no timeout, no size cap, no structured result. webfetch is the
  first-class replacement — a URL in, a structured result out, executed in the
  sandbox so the existing egress allow-list (allow-domains × allow-ports) is
  the single source of truth for what may be fetched. The guard refuses bare
  curl/wget/nc in run_shell and points at webfetch.

  @covered-by-writ faraday.webfetch-spec
  @covered-by-test faraday.harness.webfetch-test/url-validation
  Scenario: webfetch accepts http and https URLs only
    Given a webfetch url "https://github.com/a/b"
    When I build the webfetch argv
    Then the argv is a curl command with a timeout
    And the argv ends with the url

  @covered-by-test faraday.harness.webfetch-test/url-validation
  Scenario: webfetch rejects a non-http scheme
    Given a webfetch url "file:///etc/passwd"
    When I build the webfetch argv
    Then the result is a refusal naming the scheme

  @covered-by-test faraday.harness.exec-test/guard-refuses-bare-curl
  Scenario: bare curl in run_shell is refused and suggests webfetch
    Given a policy context
    When the agent runs "curl https://example.com"
    Then run_shell is refused
    And the refusal message suggests webfetch

  @covered-by-test faraday.harness.exec-test/guard-refuses-wget-and-nc
  Scenario: wget and nc are refused for the same reason
    Given a policy context
    When the agent runs "wget https://example.com"
    Then run_shell is refused
    And the refusal message suggests webfetch

  @covered-by-test faraday.harness.webfetch-test/build-argv-http-and-https
  @covered-by-test faraday.harness.webfetch-test/build-argv-rejects-non-http-scheme
