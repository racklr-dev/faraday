# racklr: nc-24FF (normal) | epic nc-B9BC faraday/console port
# M0: break the harness->console dependency cycle - board runtime to a leaf module
# Move faraday.console.board's runtime into a leaf module both harness and console depend on (decided over flipping the dep direction - less invasive). Accept: harness and console compile and test with no console<-harness edge; gates green.
#
# TRIANGULATED: the board domain (model + sampler, plane runtime stack, view
# projections) lives in the faraday.board leaf; the pure edge scanner is
# faraday.bdd.cycle-core (step defs in faraday.bdd.cycle-steps); writ spec
# faraday.cycle-spec; deftest faraday.harness.cycle-test/no-forbidden-edges.

@covered-by faraday.board

Feature: M0: break the harness->console dependency cycle - board runtime to a leaf module

    @covered-by faraday.bdd.cycle-core/forbidden-edges
    @covered-by-writ faraday.cycle-spec
    @covered-by-test faraday.harness.cycle-test/no-forbidden-edges
  Scenario: harness and console depend on the leaf, not each other
    Given the console and harness modules on the classpath
    When the board runtime is required from the new leaf module
    Then no harness ns requires a console ns and no console ns requires a harness ns
