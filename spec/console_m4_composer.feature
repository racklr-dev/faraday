# racklr: nc-BD41 (normal) | epic nc-B9BC faraday/console port
# M4: composer port
# Port the composer: draft state, tool-approval surfacing, attach/context. Accept: composer state machine handler-tested.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.composer.

@covered-by faraday.console.composer
Feature: M4: composer port

    @covered-by faraday.console.composer/state
  Scenario: the composer surfaces tool approval and attached context
    Given a composer holding a draft
    When a tool approval is requested
    Then the composer state surfaces the approval and the attached context
