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
