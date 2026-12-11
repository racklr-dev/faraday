# racklr: nc-DEAA (high) | epic nc-2BD8 faraday fleet
# M-b: instance bundle - .jimg + snapshot + boot opts as one action
# One action exports {jimg world dump (redact-cfg applied), rootfs snapshot archive, boot opts}; one restores on a target pool, verifying the runtime-version pin. Nodecode's evolutions/generations never leave the machine - the .jimg tier is faraday's portable equivalent. Accept: export->restore round-trip across two pools in tests restores the thread state.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.fleet.bundle.

@covered-by faraday.fleet.bundle
Feature: M-b: instance bundle - .jimg + snapshot + boot opts as one action

    @covered-by faraday.fleet.bundle/round-trip
  Scenario: export and restore round-trip across two pools
    Given an instance on a source pool
    When the bundle is exported and restored on a target pool
    Then the thread state is restored and the runtime-version pin is verified
