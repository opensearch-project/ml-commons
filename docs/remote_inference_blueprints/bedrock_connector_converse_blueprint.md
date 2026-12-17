# Bedrock connector blueprint example for Converse

> **Note:** `supports_structured_output: true` enables tool-use constrained decoding for agentic memory fact extraction. When set, the memory pipeline injects a `toolConfig` into the Bedrock Converse request, forcing the model to call the `extract_facts` tool and return structured JSON. See [connector action parameters](../tutorials/remote_inference.md#connector) for details.

## Available models

| Provider    | Model                 | Model ID                                | Structured output | Notes                      |
|-------------|-----------------------|-----------------------------------------|-------------------|----------------------------|
| Amazon      | Nova 2 Lite           | `us.amazon.nova-2-lite-v1:0`            | Yes               |                            |
| Anthropic   | Claude Sonnet 4.6     | `us.anthropic.claude-sonnet-4-6`        | Yes               | Used in the examples below |
| DeepSeek    | DeepSeek V3.2         | `deepseek.v3.2`                         | Yes               |                            |
| Google      | Gemma 3 27B           | `google.gemma-3-27b-it`                 | Yes               |                            |
| MiniMax     | MiniMax M2.5          | `minimax.minimax-m2.5`                  | No                | See note 3                 |
| Mistral AI  | Mistral Large 3       | `mistral.mistral-large-3-675b-instruct` | Yes               |                            |
| Mistral AI  | Devstral 2 123B       | `mistral.devstral-2-123b`               | Yes               |                            |
| Mistral AI  | Ministral 3 14B       | `mistral.ministral-3-14b-instruct`      | Yes               |                            |
| Mistral AI  | Magistral Small 2509  | `mistral.magistral-small-2509`          | No                |                            |
| Moonshot AI | Kimi K2.5             | `moonshotai.kimi-k2.5`                  | Yes               |                            |
| NVIDIA      | Nemotron 3 Super 120B | `nvidia.nemotron-super-3-120b`          | Yes               |                            |
| NVIDIA      | Nemotron 3 Nano 30B   | `nvidia.nemotron-nano-3-30b`            | Yes               |                            |
| Qwen        | Qwen3 235B 2507       | `qwen.qwen3-235b-a22b-2507-v1:0`        | Yes               |                            |
| Qwen        | Qwen3 Coder 480B      | `qwen.qwen3-coder-480b-a35b-v1:0`       | Yes               |                            |
| Qwen        | Qwen3 Next 80B        | `qwen.qwen3-next-80b-a3b`               | Yes               |                            |
| Qwen        | Qwen3 VL 235B         | `qwen.qwen3-vl-235b-a22b`               | Yes               |                            |
| xAI         | Grok 4.7              | `us.xai.grok-4.7`                       | No                | See note 3                 |
| Z.AI        | GLM 5                 | `zai.glm-5`                             | Yes               |                            |

The examples below use Claude Sonnet 4.6. To use another model, set the `model` parameter to its model ID.

**Notes**

1. IDs that start with `us.` are US geographic cross-Region [inference profiles](https://docs.aws.amazon.com/bedrock/latest/userguide/inference-profiles-support.html). Set `region` to a source Region that the model card lists for the profile. The other IDs are on-demand model IDs, so check that the model is [available in your Region](https://docs.aws.amazon.com/bedrock/latest/userguide/models-regions.html).
2. Models with `Yes` under **Structured output** return the `extract_facts` tool call that agentic memory reads when `supports_structured_output` is `true`. For models with `No`, remove `"supports_structured_output": true` from the connector. Agentic memory then falls back to prompt-based fact extraction.
3. MiniMax M2.5 and Grok 4.7 return a reasoning block before the answer. For these models, set `response_filter` to `$.output.message.content[-1].text`, which reads the last content block.

## 1. Add connector endpoint to trusted URLs:

Note: no need to do this after 2.11.0

```json
PUT /_cluster/settings
{
    "persistent": {
        "plugins.ml_commons.trusted_connector_endpoints_regex": [
            "^https://bedrock-runtime\\..*[a-z0-9-]\\.amazonaws\\.com/.*$"
        ]
    }
}
```

## 2. Create connector for Amazon Bedrock Converse:

If you are using self-managed OpenSearch, you should supply AWS credentials:

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "Amazon Bedrock Converse",
    "description": "Test connector for Amazon Bedrock Converse",
    "version": 1,
    "protocol": "aws_sigv4",
    "credential": {
        "access_key": "<PLEASE ADD YOUR AWS ACCESS KEY HERE>",
        "secret_key": "<PLEASE ADD YOUR AWS SECRET KEY HERE>",
        "session_token": "<PLEASE ADD YOUR AWS SECURITY TOKEN HERE>"
    },
    "parameters": {
        "region": "<PLEASE ADD YOUR AWS REGION HERE>",
        "service_name": "bedrock",
        "response_filter": "$.output.message.content[0].text",
        "model": "us.anthropic.claude-sonnet-4-6"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "supports_structured_output": true,
            "headers": {
                "content-type": "application/json"
            },
            "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/model/${parameters.model}/converse",
            "request_body": "{\"system\":[{\"text\":\"${parameters.system_prompt}\"}],\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"${parameters.user_prompt}\"}]}]}"
        }
    ]
}
```

If using the AWS OpenSearch Service, you can provide an IAM role arn that allows access to the bedrock service.
Refer to this [AWS doc](https://docs.aws.amazon.com/opensearch-service/latest/developerguide/ml-amazon-connector.html)

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "Amazon Bedrock Converse",
    "description": "Test connector for Amazon Converse",
    "version": 1,
    "protocol": "aws_sigv4",
    "credential": {
        "roleArn": "<PLEASE ADD YOUR AWS ROLE ARN HERE>"
    },
    "parameters": {
        "region": "<PLEASE ADD YOUR AWS REGION HERE>",
        "service_name": "bedrock",
        "response_filter": "$.output.message.content[0].text",
        "model": "us.anthropic.claude-sonnet-4-6"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "supports_structured_output": true,
            "headers": {
                "content-type": "application/json"
            },
            "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/model/${parameters.model}/converse",
            "request_body": "{\"system\":[{\"text\":\"${parameters.system_prompt}\"}],\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"${parameters.user_prompt}\"}]}]}"
        }
    ]
}
```

Sample response:
```json
{
  "connector_id": "nMopmY8B8aiZvtEZLu9B"
}
```

## 3. Create model group:

```json
POST /_plugins/_ml/model_groups/_register
{
    "name": "remote_model_group_converse",
    "description": "This is an example description"
}
```

Sample response:
```json
{
  "model_group_id": "IMobmY8B8aiZvtEZeO_i",
  "status": "CREATED"
}
```

## 4. Register model to model group & deploy model:

```json
POST /_plugins/_ml/models/_register?deploy=true
{
    "name": "amazon bedrock converse",
    "function_name": "remote",
    "model_group_id": "IMobmY8B8aiZvtEZeO_i",
    "description": "amazon bedrock converse",
    "connector_id": "nMopmY8B8aiZvtEZLu9B"
}
```

Sample response:
```json
{
  "task_id": "rMormY8B8aiZvtEZIO_j",
  "status": "CREATED",
  "model_id": "rcormY8B8aiZvtEZIe89"
}
```

## 5. Test model inference

```json
POST /_plugins/_ml/models/rcormY8B8aiZvtEZIe89/_predict
{
  "parameters": {
    "system_prompt": "You are a helpful assistant.",
    "user_prompt": "What is the meaning of life?"
  }
}
```

Sample response:
```json
{
  "inference_results": [
    {
      "output": [
        {
          "name": "response",
          "dataAsMap": {
            "response": "The meaning of life is a profound philosophical question..."
          }
        }
      ],
      "status_code": 200
    }
  ]
}
```
