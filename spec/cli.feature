@covered-by faraday.harness.cli
Feature: The CLI help is generated from the command list
  The faraday CLI's --help text is GENERATED from a single `commands` data
  structure (never hand-written), so a command added to the dispatch (e.g.
  `serve`) is documented automatically and the doc cannot drift from the list.

    @covered-by faraday.harness.cli/help-text
    @covered-by-writ faraday.cli-spec
    @covered-by-test faraday.cli-test/help-mentions-every-command
  Scenario: the help mentions every command
    Given a fresh policy context
    Then the CLI help lists every command

    @covered-by faraday.harness.cli/command-names
    @covered-by-test faraday.cli-test/commands-include-serve
  Scenario: serve is a documented command
    Given a fresh policy context
    Then the command list includes serve

  @covered-by-test faraday.cli-test/command-names-keeps-count-and-order
