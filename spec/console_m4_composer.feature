# racklr: nc-BD41 (normal) | epic nc-B9BC faraday/console port
# M4: composer port
# Port the composer: draft state, tool-approval surfacing, attach/context. Accept: composer state machine handler-tested.
#
# GREEN: the composer leaf (faraday.board.composer) carries the per-chat
# composer state - the draft, the attachments riding the next prompt, and the
# tool approval the composer surfaces - and the console adapts Ring requests
# onto it (faraday.console.composer). The steps drive the pure leaf on the
# harness classpath (where faraday.console does not resolve after M0); the
# handler-level proofs are console/test/faraday/composer_test.clj (make test).
#
# The approval request is system-side: the turn driver surfaces it through the
# board's composer-request-approval!; the operator's side - draft, attach,
# approve/deny - is the protected routes the handler test pins.

@covered-by faraday.console.composer faraday.board.composer
Feature: M4: composer port

    @covered-by faraday.board.composer/request-approval
    @covered-by-writ faraday.console-composer-spec
    @covered-by-test faraday.harness.console-composer-test/surfaces-approval-and-attached-context
  Scenario: the composer surfaces tool approval and attached context
    Given a composer holding a draft
    When a tool approval is requested
    Then the composer state surfaces the approval and the attached context

    @covered-by faraday.board.composer/resolve-approval
    @covered-by-writ faraday.console-composer-spec
    @covered-by-test faraday.harness.console-composer-test/resolving-an-approval-settles-the-composer
  Scenario: resolving an approval settles the composer
    Given a composer holding a draft
    When a tool approval is requested and approved
    Then the approval settles with the verdict and the draft is untouched
