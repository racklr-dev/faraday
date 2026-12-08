@covered-by faraday.mycelium-gate faraday.mycelium
Feature: mycelium runs on jolt (in faraday's own project, not a /tmp probe)
  mycelium is a pure-Clojure workflow graph (cells + dispatch predicates +
  schema), and faraday runs on jolt (Chez Scheme). The open questions are not
  architectural — they are acceptance facts that must be proven IN faraday's
  own deps.edn and source roots, so the proof cannot drift from the integration:
  (1) mycelium + its shims resolve and run-workflow computes inside faraday;
  (2) the JDK-class shims (java.time, clojure.spec) are supplied by
  jolt-lang/time + spec-alpha, not by a JVM; (3) the one JVM-only dependency
  (resilience4j, used only by mycelium.resilience) stays OFF the run-workflow
  critical path, so faraday realizes per-cell resilience on its own ladder
  (model-agent's breaker) instead.

    @covered-by faraday.mycelium-gate/run-workflow
  Scenario: a two-cell pipeline computes on jolt
    Given a mycelium namespace on the faraday classpath
    And a double cell and an add-ten cell registered
    When I run the start-then-add pipeline with x of 5
    Then the result is 20
    And the trace names the double and add-ten cells

    @covered-by faraday.mycelium-gate/deps-resolve
  Scenario: mycelium and its shims resolve together on jolt
    Given faraday's deps include mycelium, jolt-lang/time, and spec-alpha
    When I require mycelium.core
    Then the require succeeds without a missing-java-time error
    And the require succeeds without a missing-clojure-spec-gen error

    @covered-by faraday.mycelium-gate/resilience-is-off-critical-path
  Scenario: run-workflow does not need the JVM-only resilience4j
    Given a plain cell with no resilience policy
    When I run-workflow over that cell
    Then it completes without loading the resilience4j classes
    And the per-cell breaker is faraday model-agent's ladder, not resilience4j

    @covered-by faraday.mycelium/route
    @covered-by-writ faraday.mycelium-spec
  Scenario: the dispatch bridge routes to the first matching predicate
    Given cell data with x of 3
    When I route over a number predicate then a positive predicate
    Then the first matching result-key is returned
    And a non-matching predicate set routes to nil

    @covered-by faraday.mycelium/merge-parallel
    @covered-by-writ faraday.mycelium-spec
  Scenario: the fork-join merge folds parallel outcomes into one deterministic map
    Given three parallel member outcomes grep, outline, and read
    When I merge them
    Then the merge keys each success by its member name
    And the same outcomes merge identically in reverse order
    And a failing member lands in errors, never in results

    @covered-by faraday.mycelium/compile-system
    @covered-by-writ faraday.mycelium-spec
  Scenario: cross-workflow compile flags a shared cell's schema conflict
    Given a grep cell typed str in search and int in index
    When I compile the system
    Then the grep cell is flagged as a schema conflict
    And a shared cell with one schema is not a conflict
    And the DOT graph names the shared cells as a cluster

    @covered-by faraday.mycelium/serialize-workflow-state
    @covered-by-writ faraday.mycelium-spec
  Scenario: a halted workflow state survives yield -> store -> resume
    Given a halted workflow state with a manifest and derived fns
    When I serialize the workflow state
    Then the manifest and derived fns are dropped
    And hydrating with the manifest re-attaches it
    And the resumable subset round-trips through the durable store

    @covered-by faraday.mycelium/workflow-state->board
    @covered-by-writ faraday.mycelium-spec
  Scenario: a workflow projects into the console board as a first-class row
    Given a workflow manifest and a live loop state with an open breaker
    When I project the workflow into the board
    Then the row names the workflow and its executing cell
    And the open breaker surfaces as an open circuit
    And the last predicate decision is carried through
    And a nil manifest and state project to a bare row

    @covered-by faraday.mycelium/reassignment-brief
    @covered-by-writ faraday.mycelium-spec
  Scenario: a failed cell becomes a reassignment brief instead of a bare error
    Given a base brief for a cell and a classified error section
    When I assemble the reassignment brief
    Then the base keys are preserved and the error nests under :error
    And a step-invalid cell classifies into the repair payload
    And an open circuit yields one canonical brief shape

    @covered-by faraday.mycelium/cell-input->sandbox-request
    @covered-by-writ faraday.mycelium-spec
  Scenario: a sandbox tool's args shape into a validated request
    Given the raw args of a sandbox-bound tool cell
    When I shape the args into a sandbox request
    Then a shell argv becomes a request with the version pinned
    And a missing or empty argv is refused with a structured error
    And a non-string argv element is refused, never thrown

    @covered-by faraday.mycelium/cell-input->boot-opts
    @covered-by-writ faraday.mycelium-spec
  Scenario: a sandbox cell's request shapes into pool boot opts
    Given a shaped sandbox request with cpu mem and mounts
    When I shape the request into boot opts
    Then cpu and mem rename to cpus and memory-mib
    And mounts validate into host guest tag and readonly
    And a mount without a tag is refused with its index, never thrown
