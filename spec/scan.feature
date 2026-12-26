@covered-by faraday.harness.scan
Feature: Source scanning (outline + grep)
  The chat's file tools map a source file's top-level forms to 1-based line
  ranges and find regex matches with line numbers, so the model can read
  exactly the region it needs instead of re-reading a whole file.

    @covered-by faraday.harness.scan/outline-forms
    @covered-by-test faraday.scan-test/outline-maps-top-level-forms
  Scenario: outline maps a namespace and a defn to their line ranges
    Given the source (ns foo.bar)\n(defn baz [x] (+ x 1))\n
    When I outline the source
    Then the outline has 2 forms
    And the first form is ns foo.bar
    And the second form is defn baz on line 2

    @covered-by faraday.harness.scan/outline-forms
  Scenario: a string that looks like a defn is not a second form
    Given the source (def s "(defn fake [x] x)")\n
    When I outline the source
    Then the outline has 1 forms
    And the first form is def s

    @covered-by faraday.harness.scan/grep-lines
  Scenario: grep returns the matching line with its number
    Given the source first\nthe middle\nlast\n
    When I grep the source for middle
    Then the match is on line 2

  @covered-by-test faraday.scan-test/grep-returns-matching-lines
  @covered-by-test faraday.scan-test/multi-line-body-spans-to-end-line
  @covered-by-test faraday.scan-test/scanner-tolerates-strings-comments-chars-regex
  @covered-by-test faraday.harness.cycle-test/pure-scan-catches-generated-violations
