@covered-by faraday.harness.models
Feature: Local endpoints and the model catalog — qwen, vllm/llama.cpp on ROCm, models.dev
  faraday connects to keyless local OpenAI-compatible servers (vllm, llama.cpp,
  strata on AMD ROCm — e.g. qwen4-35b-a3b served at http://localhost:8000/v1)
  and to cloud qwen via dashscope's compatible-mode wire. The built-in :local
  alias discovers the served model from the running server's /models endpoint;
  the :qwen alias speaks dashscope compatible-mode. The models.dev catalog
  (https://models.dev/api.json) is the reference for what each provider serves.

    @covered-by faraday.harness.models/models-from-body
  Scenario: an OpenAI-style /models body lists served model ids
    Given the /models body {"data": [{"id": "qwen4-35b-a3b"}, {"id": "qwen3-30b-a3b"}]}
    When I read the served models
    Then the served models are ["qwen3-30b-a3b" "qwen4-35b-a3b"]

    @covered-by faraday.harness.models/models-from-body
  Scenario: a llama.cpp-style /models body also lists served models
    Given the /models body {"models": [{"name": "qwen4-35b-a3b"}, {"name": "glm-4.7"}]}
    When I read the served models
    Then the served models are ["glm-4.7" "qwen4-35b-a3b"]

    @covered-by faraday.harness.models/models-from-body
  Scenario: a garbage /models body yields no models, never a throw
    Given the /models body {"error": "boom"}
    When I read the served models
    Then the served models are []

    @covered-by faraday.harness.models/pick-model
  Scenario: pick-model prefers an exact id, then a prefix, then a substring
    Given the served models ["qwen4-35b-a3b" "qwen4-35b-a3b-gptq" "glm-4.7"]
    When I pick the model "qwen4-35b-a3b"
    Then the picked model is "qwen4-35b-a3b"
    When I pick the model "qwen4"
    Then the picked model is "qwen4-35b-a3b"
    When I pick the model "a3b"
    Then the picked model is "qwen4-35b-a3b"
    When I pick the model "mistral"
    Then no model is picked

    @covered-by faraday.harness.config/resolve-provider
  Scenario: the :local provider resolves without a model, never deepseek-flash
    Given the merged config
    When I resolve the built-in provider "local"
    Then the resolved base-url is "http://localhost:8000/v1"
    And the resolved provider has no model
    And the local provider entry declares no key

    @covered-by faraday.harness.config/resolve-provider
  Scenario: the :qwen provider alias speaks dashscope compatible-mode
    Given the merged config
    When I resolve the built-in provider "qwen"
    Then the resolved base-url is "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"
    And the resolved built-in model is "qwen-plus"
    And the qwen provider entry reads its key from DASHSCOPE_API_KEY

    @covered-by faraday.harness.models/local-endpoint?
  Scenario: a localhost endpoint is local, a remote one is not
    Given a local provider cfg with base-url "http://localhost:8000/v1"
    Then the endpoint is local
    Given a remote provider cfg with base-url "https://api.deepseek.com/v1"
    Then the endpoint is not local

    @covered-by faraday.harness.models/catalog-rows
  Scenario: models.dev provider entries become catalog rows with cost and limits
    Given the models.dev provider entry {"api": "https://api.deepseek.com", "models": {"deepseek-flash": {"name": "DeepSeek Flash", "limit": {"context": 1000000}, "cost": {"input": 0.05, "output": 0.4}, "tool_call": true}}}
    When I read the catalog rows
    Then the catalog row is {:id "deepseek-flash" :name "DeepSeek Flash" :context 1000000 :input-cost 0.05 :output-cost 0.4 :tool-call true}

    @covered-by faraday.harness.models/catalog-search
  Scenario: catalog search finds qwen models across providers
    Given a models.dev catalog {"alibaba": {"name": "Alibaba", "models": {"qwen-plus": {"name": "Qwen Plus", "limit": {"context": 1000000}, "tool_call": true}}}, "openai": {"name": "OpenAI", "models": {"gpt-5": {"name": "GPT-5"}}}}
    When I search the catalog for "qwen"
    Then the catalog search finds 1 model: alibaba qwen-plus

    @covered-by faraday.harness.models/local-models
  Scenario: live discovery reads /models from the running server
    Given a stubbed /models fetch returning {"data": [{"id": "qwen4-35b-a3b"}]}
    And a local provider cfg with base-url "http://127.0.0.1:18742/v1"
    When I discover the local models
    Then the discovered models are ["qwen4-35b-a3b"]

    @covered-by faraday.harness.models/check-offered
  Scenario: a picked id the listing does not offer is refused by name
    Given the served models ["halo/qwen4"]
    When I check the offered model "halo/qwen3"
    Then the offered check refuses naming "halo/qwen4"

    @covered-by faraday.harness.models/check-offered
  Scenario: an empty listing is no verdict, never a refusal
    Given the served models []
    When I check the offered model "anything"
    Then the offered check passes

    @covered-by faraday.harness.models/check-model-id
  Scenario: a display name is never translated into an id
    Given the catalog names "Qwen Plus" for alibaba qwen-plus
    When I check the model id "Qwen Plus"
    Then the model-id check refuses naming "qwen-plus"

    @covered-by faraday.harness.config/provider-key-for-url
  Scenario: a keyed endpoint's key comes from the provider block that names it
    Given the settings provider halo at base-url "https://stryx.tail1cf115.ts.net/v1"
    When I resolve the key for that url
    Then the key is the halo key
