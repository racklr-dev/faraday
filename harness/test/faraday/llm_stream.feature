Feature: streaming chat/completions reassembly

As a faraday agent loop
I want to stream model responses over curl
In order to act without waiting for the whole completion

Scenario: a plain-text stream reassembles the full answer
  Given an SSE server streaming tokens "hel" then "lo" with finish "stop"
  When the harness completes the stream
  Then the action is "hello"
  And the usage has total_tokens 12

Scenario: a tool-call stream yields a tool-call action
  Given an SSE server streaming a tool-call named "board"
  When the harness completes the stream
  Then the action is a tool-call named "board"

Scenario: a transport error surfaces the real failure
  Given an SSE server returning HTTP 401 with body "Unauthorized"
  When the harness completes the stream
  Then it throws with message including "chat/completions"

Scenario: a rendering failure does not lose the streamed response
  Given an SSE server streaming tokens "hel" then "lo" with finish "stop"
  And an on-delta hook that throws
  When the harness completes the stream
  Then the action is "hello"
