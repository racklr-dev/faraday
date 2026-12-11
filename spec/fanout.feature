Feature: Sub-agent fan-out (fork, spawn, parallel research)
  Faraday can fork child agents to parallelize research and discovery.
  An agent emits {:spawn {:children [{:task ...} ...]}} and the scheduler
  mints child threads, runs them concurrently, and folds results back.

  Background:
    Given a faraday scheduler with a fanout runtime
    And a warm VM pool with capacity >= 4

  # ---------------------------------------------------------------------------
  # Basic spawn
  # ---------------------------------------------------------------------------

  Scenario: Agent spawns children and receives folded results
    @covered-by-test faraday.scheduler-test/spawn-children
    Given a parent agent thread with task "research topic X"
    When the parent's step-fn returns {:spawn {:children [{:task "sub A"} {:task "sub B"}]}}
    Then two child threads are minted under the parent
    And each child runs to a terminal status independently
    And the parent is resumed with :subagent-results containing both outcomes
    And the parent transcript includes a :subagent-results entry

  Scenario: Spawn with empty children is rejected
    @covered-by-test faraday.turn-test/spawn-empty-invalid
    Given a parent agent
    When the step-fn returns {:spawn {:children []}}
    Then the transition is :spawn-invalid
    And no child threads are created

  Scenario: Spawn respects max-turns budget
    @covered-by-test faraday.turn-test/spawn-max-turns
    Given a parent agent at turn count == max-turns
    When the step-fn returns {:spawn {:children [{:task "x"}]}}
    Then the transition is :max-turns
    And no children are spawned

  # ---------------------------------------------------------------------------
  # Concurrency and admission
  # ---------------------------------------------------------------------------

  Scenario: Fan-out is bounded by the warm VM pool capacity
    @covered-by-test faraday.scheduler-test/fanout-bounded
    Given a VM pool with capacity 2
    When a parent spawns 5 children
    Then at most 2 children execute concurrently
    And the remaining children queue until a slot frees

  Scenario: Deep nesting is bounded by a depth limit
    @covered-by-test faraday.scheduler-test/spawn-depth-limit
    Given a max-depth of 1
    When a spawn would take the tree past that depth
    Then the scheduler rejects it, throwing "spawn depth exceeded"
    And the rejection carries the :depth it reached and the :max-depth

  Scenario: Total fan-out budget is enforced across the tree
    @covered-by-test faraday.scheduler-test/fanout-budget
    Given a fan-out budget of 1 total child threads
    When a spawn of 2 children is attempted
    Then the scheduler rejects it, throwing "fanout budget exceeded"
    And the rejection carries :current, :requested and :budget

  # ---------------------------------------------------------------------------
  # Result aggregation
  # ---------------------------------------------------------------------------

  Scenario: Parent resumes only when ALL children are terminal
    @covered-by-test faraday.scheduler-test/resume-all-terminal
    Given a parent spawned 3 children
    When child 1 and child 2 reach :done
    Then the parent remains parked
    When child 3 reaches :done
    Then the parent is resumed with all 3 outcomes

  Scenario: Child error does not block parent resumption
    @covered-by-test faraday.scheduler-test/child-error-resume
    Given a parent spawned 2 children
    When child 1 reaches :done and child 2 reaches :error
    Then the parent is resumed with outcomes [{:status :done ...} {:status :error ...}]

  Scenario: Cancelled child is treated as terminal
    @covered-by-test faraday.scheduler-test/child-cancelled-terminal
    Given a parent spawned 2 children
    When child 1 is cancelled
    Then the parent resumes without waiting for child 2

  # ---------------------------------------------------------------------------
  # Discovery / speculative fan-out
  # ---------------------------------------------------------------------------

  Scenario: Speculative fan-out with early termination
    @covered-by-test faraday.scheduler-test/speculative-early-stop
    Given a parent spawns 4 children for "find best approach"
    And :early-stop? is true (first :done child satisfies the goal)
    When child 1 completes with a result meeting the goal predicate
    Then remaining children are cancelled
    And the parent resumes with only the winning result

  Scenario: Discovery mode spawns breadth-first with dedup
    @covered-by-test faraday.scheduler-test/discovery-dedup
    Given a discovery-mode parent
    When the parent spawns children with overlapping tasks
    Then duplicate tasks (by content hash) are deduplicated
    And each unique task gets exactly one child thread

  # ---------------------------------------------------------------------------
  # Tool-level spawn (not just action-level)
  # ---------------------------------------------------------------------------

  Scenario: Spawn is an agent action, not a tool
    @covered-by-test faraday.tools-test/spawn-tool
    Given the registered tool list
    When the agent looks for a tool named "spawn"
    Then no tool of that name is registered
    And fan-out is reached through the agent's {:spawn {:children ..}} action

  Scenario: Spawned children inherit context cells
    @covered-by-test faraday.scheduler-test/child-inherits-cells
    Given a scheduler opened with context cells [1 2 3]
    When the parent spawns a child
    Then the child thread starts carrying the parent's cells