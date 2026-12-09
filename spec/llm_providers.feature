@covered-by faraday.harness.llm
Feature: Provider dialects — Anthropic Messages and OpenAI completions
  faraday speaks two provider dialects over curl, chosen by the provider's
  :provider-type: OpenAI chat/completions (the default — DeepSeek serves that
  wire too) and Anthropic's Messages API. The action contract, the usage
  billing shape and the stream accumulator are shared; only the wire dialect
  differs. Built-in aliases :openai and :anthropic ship in the defaults.

    @covered-by faraday.harness.llm-anthropic/request-body
  Scenario: the anthropic body hoists the system prompt and requires max_tokens
    Given an anthropic provider cfg with model "claude-sonnet-5" and key "test-key"
    And the messages [{:role "system" :content "you are terse"} {:role "user" :content "hi"}]
    When I build the request body
    Then the request body carries system "you are terse"
    And the request body has max_tokens 8192
    And the request body messages hold no system role
    And the request body has model "claude-sonnet-5"

    @covered-by faraday.harness.llm-anthropic/tools->anthropic
  Scenario: OpenAI function tools convert to Anthropic input_schema tools
    Given the OpenAI tool {:type "function" :function {:name "run_shell" :description "run a command" :parameters {:type "object"}}}
    When I convert the tools for anthropic
    Then the converted tool is {:name "run_shell" :description "run a command" :input_schema {:type "object"}}

    @covered-by faraday.harness.llm-anthropic/headers
  Scenario: anthropic auth carries x-api-key and the pinned version
    Given an anthropic provider cfg with model "claude-sonnet-5" and key "test-key"
    When I build the anthropic headers
    Then the headers carry "x-api-key: test-key"
    And the headers carry "anthropic-version: 2023-06-01"

    @covered-by faraday.harness.llm-anthropic/fold-event
  Scenario: an anthropic event stream reassembles text and billing
    Given the anthropic event stream [{:type "message_start" :message {:usage {:input_tokens 7}}} {:type "content_block_delta" :index 0 :delta {:type "text_delta" :text "hel"}} {:type "content_block_delta" :index 0 :delta {:type "text_delta" :text "lo"}} {:type "message_delta" :delta {:stop_reason "end_turn"} :usage {:output_tokens 3}}]
    When I fold the anthropic stream
    Then the folded content is "hello"
    And the folded finish reason is "stop"
    And the folded usage has prompt tokens 7
    And the folded usage has completion tokens 3

    @covered-by faraday.harness.llm-anthropic/fold-event
  Scenario: an anthropic tool_use stream yields the tool-call accumulator
    Given the anthropic event stream [{:type "content_block_start" :index 0 :content_block {:type "tool_use" :id "tu_1" :name "board"}} {:type "content_block_delta" :index 0 :delta {:type "input_json_delta" :partial_json "{}"}} {:type "message_delta" :delta {:stop_reason "tool_use"} :usage {:output_tokens 5}}]
    When I fold the anthropic stream
    Then the folded tool call is named "board"
    And the folded tool call has arguments "{}"

    @covered-by faraday.harness.llm/resp->result
  Scenario: an anthropic response's text content parses to the EDN action
    Given an anthropic provider cfg with model "claude-sonnet-5" and key "test-key"
    And an anthropic response whose text content is {:done "ok"}
    When the completion result is built
    Then the parsed action is {:done "ok"}

    @covered-by faraday.harness.llm/resp->result
  Scenario: an anthropic tool_use block becomes a tool-call action
    Given an anthropic provider cfg with model "claude-sonnet-5" and key "test-key"
    And an anthropic response with a tool_use block named "board" and input {:argv ["ls"]}
    When the completion result is built
    Then the action calls a tool named "board"
    And the action args are {:argv ["ls"]}

    @covered-by faraday.harness.llm-anthropic/usage
  Scenario: anthropic usage normalizes to the billing shape
    Given the anthropic usage {:input_tokens 100 :output_tokens 20 :cache_read_input_tokens 40 :cache_creation_input_tokens 60}
    When I normalize the anthropic usage
    Then the usage has prompt tokens 100
    And the usage has completion tokens 20
    And the usage has total tokens 120
    And the usage has cached input tokens 40
    And the usage has cache write tokens 60

    @covered-by faraday.harness.config/resolve-provider
  Scenario: the built-in anthropic provider resolves
    Given a clean settings surface
    When I resolve the provider "anthropic"
    Then the resolved provider type is "anthropic"
    And the resolved base url is "https://api.anthropic.com/v1"
    And the resolved model is "claude-sonnet-5"

    @covered-by faraday.harness.config/resolve-provider
  Scenario: the built-in openai provider resolves
    Given a clean settings surface
    When I resolve the provider "openai"
    Then the resolved provider type is "openai-completions"
    And the resolved base url is "https://api.openai.com/v1"
