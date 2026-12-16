@covered-by faraday.workflow-tools-test
Feature: writ-grounded workflow tools never hang the turn
  The taskboard-workdown directive hung because run_workflow dereffed
  mycelium's run synchronously with no budget: a workflow whose retry loop
  never reached :end pinned the turn thread forever. The tools now superimpose
  a writ behaviour graph over a mycelium manifest (the graph is the spec,
  mycelium's validate-workflow the gate — tbd triangulates the pair), ship a
  taskboard-drain boilerplate with a bounded retry orchestration loop, and run
  everything through a bounded runner that reports :timeout instead of hanging.

  Scenario: the drain plan claims the highest task first
    Given a board with an open high-priority task and an in-progress normal task
    When the drain plan picks the next task
    Then the in-progress task is claimed first

  Scenario: the retry orchestration loop always terminates
    Given a task whose work keeps retrying
    When the settle decision runs past the retry budget
    Then the task degrades to blocked instead of looping forever

  Scenario: a workflow is gated by its writ graph and mycelium manifest
    Given the taskboard-drain boilerplate
    When its graph and manifest are gated
    Then both gates pass

  Scenario: a hung run reports a timeout instead of pinning the turn
    Given a workflow whose cell hangs forever
    When it runs with a short timeout
    Then the run reports a timeout

  Scenario: the built-in taskboard-drain runs by name
    Given no saved manifest in the workflows folder
    When the taskboard-drain workflow runs by name on an empty board
    Then it completes with status ok
