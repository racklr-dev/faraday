Feature: The shell guard allows read-only cat/head pipelines
  The run_shell guard refuses commands it considers unsafe. Read-only
  pipelines such as `cat file | head -n` and `find ... | head` are safe
  and must be allowed; refusing them blocks legitimate inspection work.
  The guard must still refuse genuinely dangerous uses (whole-file cat,
  shell redirection to files, etc.). The piped commands live in quoted step
  text (not an Examples table) because jolt.gherkin's table rows split on the
  same `|` the commands contain.

  @covered-by-test faraday.harness.exec-test/guard-allows-cat-piped-to-head
  Scenario: Read-only cat piped to head is allowed
    Given a policy context
    When the agent runs "cat deps.edn | head -60"
    Then run_shell is allowed
    And the command executes

    @covered-by-test faraday.harness.exec-test/guard-allows-cat-piped-to-head
  Scenario: A read-only cat piped to a counted head is allowed
    Given a policy context
    When the agent runs "cat file.txt | head -n 20"
    Then run_shell is allowed
    And the command executes

    @covered-by-test faraday.harness.exec-test/guard-allows-cat-piped-to-head
  Scenario: A read-only cat piped to a bare head is allowed
    Given a policy context
    When the agent runs "cat log.txt | head"
    Then run_shell is allowed
    And the command executes

  @covered-by-test faraday.harness.exec-test/guard-allows-find-piped-to-head
  Scenario: Read-only find piped to head is allowed
    Given a policy context
    When the agent runs "find ~/.m2 ~/.gitlibs /nix/store -path '*jolt*gherkin*' 2>/dev/null | head"
    Then run_shell is allowed
    And the command executes

  @covered-by-test faraday.harness.exec-test/guard-allows-sh-c-read-only-pipeline
  Scenario: sh -c with a read-only pipeline is allowed
    Given a policy context
    When the agent runs "sh -c 'cd /home/jm/projects/jolt/faraday && cat deps.edn | head -60'"
    Then run_shell is allowed
    And the command executes

  @covered-by-test faraday.harness.exec-test/guard-refuses-whole-file-cat
  Scenario: Catting a whole file is still refused when read_file is the right tool
    Given a policy context
    When the agent runs "cat deps.edn"
    Then run_shell is refused
    And the refusal message suggests using read_file instead

  @covered-by-test faraday.harness.exec-test/guard-refuses-shell-redirection
  Scenario: Shell redirection to a file is still refused when no task is claimed
    Given an unclaimed guard context
    When the agent runs "cat deps.edn > out.txt"
    Then run_shell is refused
