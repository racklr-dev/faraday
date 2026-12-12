# racklr: nc-D613 (normal) | epic nc-B9BC faraday/console port
# M3: chat handler port (chat.clj) - flat multi-chat sessions
# Port chat.clj: send/stream/steer a chat over SSE; flat multi-chat first
# (nodecode model, decision 12); dsh session-tree/project grouping later if
# wanted. Accept: a chat round-trips through the handler in tests.
#
# GREEN: the pure chat session leaf (faraday.board.chat) carries the flat
# multi-chat store - send/stream/steer - and the console adapts Ring requests
# onto it (faraday.console.chat). The steps drive the pure leaf on the harness
# classpath (where faraday.console does not resolve after M0); the handler-level
# proofs are console/test/faraday/{chat,handler}_test.clj (make test).
#
# The lockstep canary (faraday.harness.console-chat-test) pins the leaf's fold
# against faraday.harness.stream/fold-event so the two can never drift.

@covered-by faraday.console.chat faraday.board.chat
Feature: M3: chat handler port (chat.clj) - flat multi-chat sessions

    @covered-by faraday.board.chat/send-message
    @covered-by-writ faraday.console-chat-spec
    @covered-by-test faraday.harness.console-chat-test/fold-event-lockstep-with-harness-stream
  Scenario: a chat round-trips through the handler
    Given a flat multi-chat session
    When a message is sent and streamed over SSE
    Then the chat round-trips with steered updates

    @covered-by faraday.board.chat/steer
    @covered-by-writ faraday.console-chat-spec
    @covered-by-test faraday.harness.console-chat-test/a-chat-round-trips-through-the-store
  Scenario: steering a running turn queues the update
    Given a flat multi-chat session
    When a steer arrives while the turn is running
    Then the steer queues and a steer off a finished turn is a no-op
