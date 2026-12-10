@covered-by faraday.harness.app
Feature: The agent batches independent tool calls
  qwen4-35b-a3b emits 2-4 tool_calls in one response (confirmed live against
  dashscope), and faraday already parses them into a :tool-calls batch and runs
  them concurrently via run-batch. The only thing blocking batching was the
  system prompt saying "each reply is one tool call" — it now invites batches of
  independent calls, so the model stops fetching one file per turn.

    @covered-by faraday.harness.app/agentic-system
  Scenario: the system prompt invites batching independent calls
    Given the agentic system prompt
    Then it invites a batch of independent tool calls
    And it has a Batching rule that says run concurrently

    @covered-by faraday.harness.llm/resp->result
  Scenario: a response with several tool_calls parses to a batch
    Given a chat response with two read_file tool_calls
    When I turn the response into an action
    Then the response yields a batch of 2 tool calls

    @covered-by faraday.harness.llm/resp->result
  Scenario: a response with one tool_call parses to a single call
    Given a chat response with one read_file tool_call
    When I turn the response into an action
    Then the response yields a single tool call
