@covered-by faraday.harness
Feature: Taskboard (the board tools)
  The taskboard is the durable record of what is being done and whether it is
  done: a task is added to a project, lists back, and its status transitions
  (claimed in_progress, then done).

    @covered-by faraday.harness/task-add!
  Scenario: adding a task lists it on the board
    Given a fresh policy context
    Given a taskboard at a temporary path
    When I add a task titled retire the old pool
    Then the board lists 1 task

    @covered-by faraday.harness/task-set-status!
  Scenario: a task transitions from open to done
    Given a fresh policy context
    Given a taskboard at a temporary path
    When I add a task titled retire the old pool
    When I mark the task done
    Then the task status is done

    @covered-by faraday.harness/task-set-status!
  Scenario: a task can be blocked (the open-issues gate reads it)
    Given a fresh policy context
    Given a taskboard at a temporary path
    When I add a task titled retire the old pool
    When I mark the task blocked
    Then the task status is blocked

    @covered-by faraday.harness/migrate-stale-tasks!
  Scenario: a stale open task migrates to backlog
    Given a fresh policy context
    Given a taskboard at a temporary path
    When I add a task titled retire the old pool
    When I age the task 20 days
    When I migrate stale tasks
    Then the task status is backlog
