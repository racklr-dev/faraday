# racklr: nc-D613 (normal) | epic nc-B9BC faraday/console port
# M3: chat handler port (chat.clj) - flat multi-chat sessions
# Port chat.clj: send/stream/steer a chat over SSE; flat multi-chat first (nodecode model, decision 12); dsh session-tree/project grouping later if wanted. Accept: a chat round-trips through the handler in tests.
#
# RED SCAFFOLD (fail-before): these steps have no step-def yet, so make spec
# reports them undefined. To turn green: add step-defs to
# harness/src/faraday/bdd/steps.clj, extract the pure fn into its own ns, and add
# the writ spec + deftest the board names for faraday.console.chat.

@covered-by faraday.console.chat
Feature: M3: chat handler port (chat.clj) - flat multi-chat sessions

    @covered-by faraday.console.chat/round-trip
  Scenario: a chat round-trips through the handler
    Given a flat multi-chat session
    When a message is sent and streamed over SSE
    Then the chat round-trips with steered updates
