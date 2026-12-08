Feature: Grep does not exhaust file descriptors
  The grep tool walks directory trees and opens many files. It must close
  every handle it opens, so a single search over a large tree does not
  fail with "Too many open files". If the process fd ceiling is genuinely
  reached, grep must fail with a clear, actionable error instead of
  aborting silently mid-search.

  @covered-by-test faraday.harness.grep-test/grep-does-not-leak-file-handles
  Scenario: Grepping a large tree does not exhaust file descriptors
    Given a policy context with an fd ceiling of N
    And a fixture tree containing more than N files
    When the grep tool searches the fixture tree
    Then grep succeeds
    And the open file descriptor count after the search is not greater than before the search

  @covered-by-test faraday.harness.grep-test/grep-closes-each-file-before-opening-the-next
  Scenario: Grep holds at most one file handle per file at a time
    Given a policy context with an instrumented file system
    When the grep tool searches a fixture tree
    Then no file is opened more than once
    And every opened file is closed before the next file is opened

  @covered-by-test faraday.harness.grep-test/grep-reports-fd-exhaustion-clearly
  Scenario: Genuine fd exhaustion produces an actionable error
    Given a policy context whose fd ceiling is artificially low
    And a fixture tree that exceeds that ceiling
    When the grep tool searches the fixture tree
    Then the tool result is an error
    And the error message mentions file descriptors ("Too many open files")
    And the error suggests narrowing the search path or using a path-scoped grep