@covered-by faraday.thread
Feature: Thread-keyed sandbox store
  A ThreadId keys an agent's sandbox and repo state: first use acquires a pool
  worker and mounts the thread's worktree; later calls reuse that warm worker;
  yield!/resume! hibernate to and restore from a snapshot; rap-hook runs every
  invocation on its owning thread's sandbox.

    @covered-by faraday.thread/exec!
    @covered-by-test faraday.thread-test/exec-runs-argv-in-repo-cwd
  Scenario: exec runs argv in the thread's repo working directory
    Given a thread store over a fake pool
    When thread thr-a execs
    Then the exec returns exit 0
    And the pool acquired 1 sandbox
    And the repo mounts at /srv/repos/demo under tag repo
    And the exec ran in the repo working directory

    @covered-by faraday.thread/exec!
    @covered-by-test faraday.thread-test/same-thread-reuses-sandbox
  Scenario: the same thread reuses its warm sandbox
    Given a thread store over a fake pool
    When thread thr-a execs
    And thread thr-a execs
    Then the pool acquired 1 sandbox

    @covered-by faraday.thread/exec!
    @covered-by-test faraday.thread-test/different-thread-acquires-fresh
  Scenario: a different thread acquires a fresh sandbox
    Given a thread store over a fake pool
    When thread thr-a execs
    And thread thr-b execs without a repo
    Then the pool acquired 2 sandboxes
    And the last sandbox has no repo mount

    @covered-by faraday.thread/yield!
    @covered-by-test faraday.thread-test/yield-and-resume-round-trip
  Scenario: yield suspends and resume restores the sandbox
    Given a thread store over a fake pool
    When thread thr-a execs
    And thread thr-a yields
    Then the yield returned a snapshot reference
    And the store has 0 live and 1 hibernated
    When thread thr-a resumes
    Then the store has 1 live and 0 hibernated

    @covered-by faraday.thread/rap-hook
    @covered-by-test faraday.thread-test/rap-hook-executes-on-thread
  Scenario: rap-hook runs the invocation on the owning thread
    Given a thread store over a fake pool
    When thread thr-a execs
    And the rap hook runs for thread thr-a
    Then the rap hook reports ok

    @covered-by faraday.thread/close-thread!
    @covered-by-test faraday.thread-test/close-thread-forgets-entry
  Scenario: closing a thread forgets its sandbox and repo
    Given a thread store over a fake pool
    When thread thr-a execs
    And thread thr-b execs without a repo
    And thread thr-a is closed
    Then thread thr-a is forgotten
    And thread thr-b is still held

  @covered-by-test faraday.thread-test/new-store-requires-pool-and-root
