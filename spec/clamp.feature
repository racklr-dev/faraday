@covered-by faraday.calculus.clamp/clamp-text faraday.calculus.clamp/clamp-result
Feature: Large-read block — truncate oversized tool results, point at a paginated read
  The hard block on large reads: a tool result over the ceiling never rides
  into the transcript whole. Its text is truncated and a trailer suggests a
  line-numbered read (read_file :start/:end, sed -n) or paging. The block is
  pure and idempotent — it never alters the tool's status/exit, and clamping an
  already-clamped result is a no-op — so the file on disk stays canonical and
  the model re-reads the span it needs.

    @covered-by faraday.calculus.clamp/clamp-text
    @covered-by-writ faraday.calculus-clamp-spec
  Scenario: a small read passes through untouched
    Given a fresh policy context
    When I clamp a small text under the limit
    Then the text passes through untouched

    @covered-by faraday.calculus.clamp/clamp-text
    @covered-by-writ faraday.calculus-clamp-spec
  Scenario: a large read is truncated to the limit
    Given a fresh policy context
    When I clamp a large text over the limit
    Then the text is truncated to the limit

    @covered-by faraday.calculus.clamp/clamp-text
    @covered-by-writ faraday.calculus-clamp-spec
  Scenario: the truncation suggests a line-numbered read
    Given a fresh policy context
    When I clamp a large text over the limit
    Then the truncation suggests a line-numbered read

    @covered-by faraday.calculus.clamp/clamp-result
    @covered-by-writ faraday.calculus-clamp-spec
  Scenario: a clamped tool result keeps its status and exit
    Given a fresh policy context
    When I clamp a large tool result
    Then the result keeps its status and exit

    @covered-by faraday.calculus.clamp/clamp-result
    @covered-by-writ faraday.calculus-clamp-spec
  Scenario: clamping is idempotent
    Given a fresh policy context
    When I clamp the same large result twice
    Then clamping is idempotent
