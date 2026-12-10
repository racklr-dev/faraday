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

    @covered-by faraday.harness.convergence/stall-action
  Scenario: a streak below the max stall keeps the loop going
    Given a stall decision context progressed true streak 2 nudges 0
    When I decide the stall action with a max stall of 3
    Then the stall action is :none

    @covered-by faraday.harness.convergence/stall-action
  Scenario: a drifted agent with escapes left gets a nudge to act
    Given a stall decision context progressed true streak 3 nudges 0
    When I decide the stall action with a max stall of 3
    Then the stall action is :nudge

    @covered-by faraday.harness.convergence/stall-action
  Scenario: once the escapes are spent the stall branch forces the final answer
    Given a stall decision context progressed true streak 3 nudges 2
    When I decide the stall action with a max stall of 3
    Then the stall action is :force

    @covered-by faraday.harness.convergence/stall-action
  Scenario: an agent that never progressed is left to the read cap and budget
    Given a stall decision context progressed false streak 5 nudges 0
    When I decide the stall action with a max stall of 3
    Then the stall action is :none

    @covered-by faraday.harness.convergence/stall-nudge-note
  Scenario: the stall nudge names the idle calls and demands the edit
    Given a stall decision context progressed true streak 4 nudges 0
    When I build the stall nudge note
    Then the stall nudge note names 4 idle calls
    And the stall nudge note tells the agent to make the edit

    @covered-by faraday.harness.convergence/force-final-text
  Scenario: a done action becomes the force-final text
    Given the model gave a done answer
    When I take the force-final text
    Then the force-final text is the done answer

    @covered-by faraday.harness.convergence/force-final-text
  Scenario: a plain-text reply becomes the force-final text
    Given the model gave a plain text answer
    When I take the force-final text
    Then the force-final text is the plain reply

    @covered-by faraday.harness.convergence/force-final-text
  Scenario: a tool call instead of an answer yields no force-final text
    Given the model disobeyed by calling board
    When I take the force-final text
    Then the force-final text is nothing

    @covered-by faraday.harness.convergence/disobedience-note
  Scenario: the disobedience note names the tool the agent kept reaching for
    Given the model disobeyed by calling board
    When I build the disobedience note
    Then the disobedience note names board
    And the disobedience note says the task is left open

    @covered-by faraday.harness.convergence/rescue-decision
  Scenario: a rescue already ran once, so the guard stops and force-finals
    Given a rescue at depth 1
    And a rescue call is configured
    When I decide the rescue
    Then the rescue decision is :stop

    @covered-by faraday.harness.convergence/rescue-decision
  Scenario: a stopped loop escalates when the setup configured a deeper thinker
    Given a rescue at depth 0
    And a rescue call is configured
    When I decide the rescue
    Then the rescue decision is :escalate

    @covered-by faraday.harness.convergence/rescue-decision
  Scenario: without a configured deeper thinker the rescue guides the same model
    Given a rescue at depth 0
    And no rescue call is configured
    When I decide the rescue
    Then the rescue decision is :guide

    @covered-by faraday.harness.convergence/corrective-brief
  Scenario: the read-marathon brief ends the reading phase and demands action
    Given a corrective brief for :read-marathon with diagnosis 30
    When I build the brief
    Then the brief names 30 calls
    And the brief says the reading phase is over

    @covered-by faraday.harness.convergence/corrective-brief
  Scenario: the drift brief demands finishing the work
    Given a corrective brief for :drift-after-progress with diagnosis 3
    When I build the brief
    Then the brief says finish the work

    @covered-by faraday.harness.convergence/default-rescue-turns
  Scenario: the rescue budget is small on purpose
    When I read the default rescue turns
    Then the default rescue turns is 6
