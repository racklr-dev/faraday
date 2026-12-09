@covered-by faraday.harness.convergence
Feature: Convergence guards - stop the read-marathon thrash
  Session da683852 (qwen4-35b-a3b) ran ~134 consecutive no-progress calls,
  ignored 28 'act on it' dedup notes, called board {} 20 times, and died on
  'ran out of tool turns'. The loop's stall counter never armed because it is
  gated on progress (mutations), so a pure-read marathon slipped through. These
  pure guards decide enforcement: a read-cap that forces convergence regardless
  of progress, and a dedup escalation that refuses a call the model keeps
  re-issuing. Nudges do not converge a weak model, so these refuse or force.

    @covered-by faraday.harness.convergence/converge-decision
  Scenario: a streak below the read cap keeps the loop going
    Given a no-progress streak of 10
    When I decide convergence with a read cap of 30
    Then the convergence decision is :none

    @covered-by faraday.harness.convergence/converge-decision
  Scenario: a streak at the read cap forces convergence
    Given a no-progress streak of 30
    When I decide convergence with a read cap of 30
    Then the convergence decision is :force

    @covered-by faraday.harness.convergence/converge-note
  Scenario: the force note names the streak and demands an answer
    Given a no-progress streak of 42
    When I build the convergence note
    Then the note mentions 42 tool calls
    And the note tells the model to stop and give a final answer

    @covered-by faraday.harness.convergence/dedup-decision
  Scenario: a few cached repeats replay with the act-on-it note
    Given 2 cached repeats of board
    When I decide dedup with an escalate cap of 3
    Then the dedup decision is :replay

    @covered-by faraday.harness.convergence/dedup-decision
  Scenario: a cached repeat past the cap is refused and the note names the tool
    Given 3 cached repeats of board
    When I decide dedup with an escalate cap of 3
    Then the dedup decision is :refuse
    And the dedup refusal note names board

    @covered-by faraday.harness.convergence/trailing-no-progress-streak
  Scenario: the streak counts trailing no-progress entries and stops at progress
    Given a transcript ending read, read, mutate, read
    When I count the trailing no-progress streak
    Then the no-progress streak is 1
    Given a transcript ending read, read, read
    When I count the trailing no-progress streak
    Then the no-progress streak is 3
