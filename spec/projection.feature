@covered-by faraday.agent.projection/project faraday.calculus.mdmin/compress faraday.calculus.mdmin/chunk
Feature: Context projection — a paginated mdmin view over an untouched ledger
  The projection pipeline the model-agent rides: mdmin compress sheds
  redundancy, headings chunk it into pages, page 0 is the table of contents,
  and every page footer carries a memo: handle so compressed-away text stays
  recoverable through faraday.memo. Projecting is a pure read: the ledger is
  canonical and append-only, and the projection is recomputable from it.

    @covered-by faraday.calculus.mdmin/compress
    @covered-by-writ faraday.calculus-mdmin-spec
  Scenario: aggressive compression sheds filler phrases
    Given a fresh policy context
    When I compress a filler-laden doc at the aggressive strategy
    Then the compressed doc drops the filler phrase

    @covered-by faraday.calculus.mdmin/compress
    @covered-by-writ faraday.calculus-mdmin-spec
  Scenario: compression is deterministic
    Given a fresh policy context
    When I compress the same doc twice
    Then both projections are identical

    @covered-by faraday.calculus.mdmin/chunk
    @covered-by-writ faraday.calculus-mdmin-spec
  Scenario: headings chunk a doc into section pages
    Given a fresh policy context
    When I chunk a two-section doc
    Then there are 2 pages

    @covered-by faraday.agent.projection/project
  Scenario: page 0 is the table of contents
    Given a fresh policy context
    When I project a sectioned doc
    Then page 0 lists the sections

    @covered-by faraday.agent.projection/project
  Scenario: every page footer carries a recoverable memo handle
    Given a fresh policy context
    When I project a sectioned doc
    Then page 1 carries a memo handle that resolves
