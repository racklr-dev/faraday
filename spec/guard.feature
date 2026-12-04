@covered-by faraday.harness.guard
Feature: Claim-before-work guard
  Work is scoped to a claimed task: any work tool is hard-refused with a
  critique until the agent claims a task, while the board and memory tools
  that let it find and claim work stay reachable.

    @covered-by faraday.harness.guard/verdict
  Scenario: an unclaimed read is refused with a critique
    Given a fresh policy context
    Given no task is claimed
    When the agent calls read_file {:path "x"}
    Then the call is refused with No task is claimed

    @covered-by faraday.harness.guard/verdict
  Scenario: an unclaimed read-only shell command is refused too
    Given a fresh policy context
    Given no task is claimed
    When the agent calls run_shell {:argv ["ls"]}
    Then the call is refused with No task is claimed

    @covered-by faraday.harness.guard/verdict
  Scenario: the board tool stays reachable without a claim
    Given a fresh policy context
    Given no task is claimed
    When the agent calls board
    Then the call is allowed

    @covered-by faraday.harness.guard/verdict
  Scenario: creating a task stays reachable without a claim
    Given a fresh policy context
    Given no task is claimed
    When the agent calls task_add {:title "t"}
    Then the call is allowed

    @covered-by faraday.harness.guard/claimed?
  Scenario: claiming a task opens the work gates
    Given a fresh policy context
    Given a task is claimed
    When the agent calls read_file {:path "x"}
    Then the call is allowed

    @covered-by faraday.harness.guard/claimed?
  Scenario: claiming a task opens the shell gates too
    Given a fresh policy context
    Given a task is claimed
    When the agent calls run_shell {:argv ["touch" "x"]}
    Then the call is allowed
