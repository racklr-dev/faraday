@covered-by faraday.harness.config/resolve-sandbox
Feature: The sandbox guest's memory is a setting and a tool
  The chat sandbox used to boot at jolt-microvm's 512 MiB default with no way to
  change it and no way to see it: an agent whose workload needed more OOM-killed
  the guest. libkrun sets RAM inside boot! and has no resize, so the memory is a
  boot-time setting, and changing it re-boots the guest.

    @covered-by faraday.harness.config/resolve-sandbox
  Scenario: the knob resolves from settings
    Given a settings sandbox with memory_mib 2048
    When I resolve the sandbox surface
    Then the guest memory is 2048

    @covered-by faraday.harness.config/resolve-sandbox
  Scenario: an unconfigured sandbox names no memory
    Given a settings sandbox with no memory
    When I resolve the sandbox surface
    Then the guest memory is unset

    @covered-by faraday.harness.config/sandbox-memory-floor
  Scenario: a memory ask below the floor is refused by name
    Given a settings sandbox with memory_mib 64
    When I resolve the sandbox surface
    Then resolving the sandbox refuses, naming "sandbox.memory_mib"

    @covered-by faraday.harness.config/sandbox-memory-ceiling
  Scenario: a memory ask over the ceiling is refused, naming the knob to raise
    Given a settings sandbox with memory_mib 99999
    When I resolve the sandbox surface
    Then resolving the sandbox refuses, naming "max_memory_mib"

    @covered-by faraday.harness.config/sandbox-memory-ceiling-for
  Scenario: an operator-raised ceiling admits a bigger guest
    Given a settings sandbox with memory_mib 12000 and max_memory_mib 16384
    When I resolve the sandbox surface
    Then the guest memory is 12000

    @covered-by faraday.harness.sandbox-memory/set!
  Scenario: the tool reports rather than re-boots when nothing is asked
    Given a fake sandbox factory
    When the agent asks for the guest memory
    Then the reply reports the current allocation
    And the pool was never asked

    @covered-by faraday.harness.sandbox-memory/set!
  Scenario: the tool re-boots the guest at the asked size
    Given a fake sandbox factory
    When the agent asks for 2048 MiB
    Then the factory was asked for 2048 MiB
    And the reply names the new size

    @covered-by faraday.harness.sandbox-memory/set!
  Scenario: a refused ask never reaches the pool
    Given a fake sandbox factory
    When the agent asks for 64 MiB
    Then the pool was never asked
