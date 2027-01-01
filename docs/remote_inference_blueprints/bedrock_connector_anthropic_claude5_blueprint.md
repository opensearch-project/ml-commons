# Bedrock connector blueprint example for Claude 5 and recent Claude 4 models

This blueprint covers the latest Anthropic Claude models on Amazon Bedrock in two modes:

- Standard mode.
- [Adaptive thinking](https://docs.aws.amazon.com/bedrock/latest/userguide/claude-messages-adaptive-thinking.html) mode, where Claude decides when and how much to think before it answers. You guide it with `output_config.effort` instead of a fixed `budget_tokens`. Adaptive thinking replaces extended thinking, which the Claude 3.7 and Claude 4 blueprints use. Most models in the table reject `"thinking": {"type": "enabled"}`. Claude Opus 4.6 and Sonnet 4.6 still accept it, but adaptive thinking works on every model in the table.

Both modes accept an optional `system` parameter for a system prompt.

## Available models

Every model in this table supports both modes.

| Model             | Inference profile ID              | Notes                                |
|-------------------|-----------------------------------|--------------------------------------|
| Claude Fable 5.2  | `us.anthropic.claude-fable-5-2`   | Requires `aws_review`, see note 3    |
| Claude Fable 5.1  | `us.anthropic.claude-fable-5-1`   | Requires `aws_review`, see note 3    |
| Claude Fable 5    | `us.anthropic.claude-fable-5`     | Requires `aws_review`, see note 3    |
| Claude Opus 5.5   | `us.anthropic.claude-opus-5-5`    |                                      |
| Claude Opus 5     | `us.anthropic.claude-opus-5`      |                                      |
| Claude Sonnet 5.5 | `us.anthropic.claude-sonnet-5-5`  | Used in the examples below           |
| Claude Sonnet 5   | `us.anthropic.claude-sonnet-5`    |                                      |
| Claude Haiku 5.5  | `us.anthropic.claude-haiku-5-5`   |                                      |
| Claude Opus 4.8   | `us.anthropic.claude-opus-4-8`    |                                      |
| Claude Opus 4.7   | `us.anthropic.claude-opus-4-7`    |                                      |
| Claude Opus 4.6   | `us.anthropic.claude-opus-4-6-v1` |                                      |
| Claude Sonnet 4.6 | `us.anthropic.claude-sonnet-4-6`  |                                      |

The examples below use Claude Sonnet 5.5. To use another model, set the `model` parameter to its inference profile ID.

**Notes**

1. The IDs above are US geographic cross-Region [inference profiles](https://docs.aws.amazon.com/bedrock/latest/userguide/inference-profiles-support.html). Set `region` to a source Region that the model card lists for the profile. Most models also have a `global.` profile.
2. For Claude Haiku 4.5, use the [Claude 4 blueprint](bedrock_connector_anthropic_claude4_blueprint.md). This model supports extended thinking but not adaptive thinking.
3. Claude Fable 5 models require the `aws_review` [data retention](https://docs.aws.amazon.com/bedrock/latest/userguide/data-retention.html) mode. The legacy `provider_data_share` mode also works. In `aws_review` mode, AWS retains inputs and outputs for automated or human review, and doesn't share them with the model provider. To use these models without changing the mode for your whole account, create an Amazon Bedrock [project](https://docs.aws.amazon.com/bedrock/latest/userguide/projects.html) with the `aws_review` mode. The role or user that the connector uses needs `bedrock:InvokeModel` on the model, its inference profile and the project. Then add the project ID to the connector `headers`:

    ```json
    "headers": {
        "content-type": "application/json",
        "X-Amzn-Bedrock-ProjectIdentifier": "<YOUR PROJECT ID>"
    }
    ```

    Projects on the bedrock-runtime endpoint are in preview.

## 1. Add connector endpoint to trusted URLs:

Note: This step is only necessary for OpenSearch versions prior to 2.11.0.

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

## 2. Standard mode

If you would like to use the adaptive thinking mode, skip to [section 3](#section3).

In standard mode, the request doesn't set `thinking`, so each model uses its own default. Some models think by default. For example, Claude Sonnet 5.5 uses adaptive thinking at `high` effort unless the request says otherwise. See the [Claude Sonnet 5.5 model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-anthropic-claude-sonnet-5-5.html).

### 2.1 Create connector

If you are using self-managed OpenSearch, you should supply AWS credentials:

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "Amazon Bedrock Claude Sonnet 5.5",
    "description": "Test connector for Amazon Bedrock Claude Sonnet 5.5",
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
        "max_tokens": 8000,
        "temperature": 1,
        "anthropic_version": "bedrock-2023-05-31",
        "model": "us.anthropic.claude-sonnet-5-5"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "headers": {
                "content-type": "application/json"
            },
            "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/model/${parameters.model}/invoke",
            "request_body": "{ \"anthropic_version\": \"${parameters.anthropic_version}\", \"max_tokens\": ${parameters.max_tokens}, \"temperature\": ${parameters.temperature}, \"messages\": ${parameters.messages}, \"system\": \"${parameters.system:-}\" }"
        }
    ]
}
```

If using AWS OpenSearch Service, you can provide an IAM role ARN that allows access to the Bedrock service.
Refer to this [AWS doc](https://docs.aws.amazon.com/opensearch-service/latest/developerguide/ml-amazon-connector.html)

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "Amazon Bedrock Claude Sonnet 5.5",
    "description": "Test connector for Amazon Bedrock Claude Sonnet 5.5",
    "version": 1,
    "protocol": "aws_sigv4",
    "credential": {
        "roleArn": "<PLEASE ADD YOUR AWS ROLE ARN HERE>"
    },
    "parameters": {
        "region": "<PLEASE ADD YOUR AWS REGION HERE>",
        "service_name": "bedrock",
        "max_tokens": 8000,
        "temperature": 1,
        "anthropic_version": "bedrock-2023-05-31",
        "model": "us.anthropic.claude-sonnet-5-5"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "headers": {
                "content-type": "application/json"
            },
            "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/model/${parameters.model}/invoke",
            "request_body": "{ \"anthropic_version\": \"${parameters.anthropic_version}\", \"max_tokens\": ${parameters.max_tokens}, \"temperature\": ${parameters.temperature}, \"messages\": ${parameters.messages}, \"system\": \"${parameters.system:-}\" }"
        }
    ]
}
```

Sample response:

```json
{
    "connector_id": "DFbKgKIBMlBvKGu-bS39"
}
```

### 2.2 Register model

```json
POST /_plugins/_ml/models/_register?deploy=true
{
    "name": "anthropic.claude-sonnet-5-5",
    "function_name": "remote",
    "description": "Claude Sonnet 5.5 model",
    "connector_id": "DFbKgKIBMlBvKGu-bS39"
}
```

Sample response:

```json
{
    "task_id": "DVbKgKIBMlBvKGu-bi0h",
    "status": "CREATED",
    "model_id": "DlbKgKIBMlBvKGu-bi1g"
}
```

### 2.3 Test model inference

```json
POST /_plugins/_ml/models/DlbKgKIBMlBvKGu-bi1g/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "user",
        "content": [
          {
            "type": "text",
            "text": "How many states are in the USA?"
          }
        ]
      }
    ]
  }
}
```

Sample response:

```json
{
    "inference_results": [{
        "output": [{
            "name": "response",
            "dataAsMap": {
                "model": "claude-sonnet-5-5",
                "id": "msg_bdrk_ukiidtgjgrdqgeyuu6nx2us3j3hbskwndwh54dskeff2vymuuvdq",
                "type": "message",
                "role": "assistant",
                "content": [{
                    "type": "text",
                    "text": "There are **50 states** in the United States of America.\n\nThe most recent two to join were Alaska and Hawaii, which became the 49th and 50th states in 1959. The U.S. also includes Washington, D.C. (a federal district, not a state), as well as territories such as Puerto Rico, Guam, the U.S. Virgin Islands, American Samoa, and the Northern Mariana Islands."
                }],
                "container": null,
                "stop_reason": "end_turn",
                "stop_sequence": null,
                "stop_details": null,
                "usage": {
                    "input_tokens": 17,
                    "cache_creation_input_tokens": 0,
                    "cache_read_input_tokens": 0,
                    "cache_creation": {
                        "ephemeral_5m_input_tokens": 0,
                        "ephemeral_1h_input_tokens": 0
                    },
                    "output_tokens": 129,
                    "output_tokens_details": {
                        "thinking_tokens": 0
                    },
                    "service_tier": "standard"
                }
            }
        }],
        "status_code": 200
    }]
}
```

To give the model a system prompt, add the `system` parameter:

```json
POST /_plugins/_ml/models/DlbKgKIBMlBvKGu-bi1g/_predict
{
  "parameters": {
    "system": "Reply with only a number.",
    "messages": [
      {
        "role": "user",
        "content": [
          {
            "type": "text",
            "text": "How many states are in the USA?"
          }
        ]
      }
    ]
  }
}
```

Sample response:

```json
{
    "inference_results": [{
        "output": [{
            "name": "response",
            "dataAsMap": {
                "model": "claude-sonnet-5-5",
                "id": "msg_bdrk_p5fgb7wptxhz2r4xdw6l6clxq5shrpn425vd4eujihtwzo225yoq",
                "type": "message",
                "role": "assistant",
                "content": [{
                    "type": "text",
                    "text": "50"
                }],
                "container": null,
                "stop_reason": "end_turn",
                "stop_sequence": null,
                "stop_details": null,
                "usage": {
                    "input_tokens": 26,
                    "cache_creation_input_tokens": 0,
                    "cache_read_input_tokens": 0,
                    "cache_creation": {
                        "ephemeral_5m_input_tokens": 0,
                        "ephemeral_1h_input_tokens": 0
                    },
                    "output_tokens": 3,
                    "output_tokens_details": {
                        "thinking_tokens": 0
                    },
                    "service_tier": "standard"
                }
            }
        }],
        "status_code": 200
    }]
}
```

## <a id="section3"></a>3. Adaptive thinking mode

In adaptive thinking mode, Claude decides when and how much to think based on each request. The `effort` parameter guides how much thinking Claude does, for example `low`, `medium` or `high`. Supported values depend on the model. See the Bedrock [adaptive thinking documentation](https://docs.aws.amazon.com/bedrock/latest/userguide/claude-messages-adaptive-thinking.html) for details.

### 3.1 Create connector

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "Amazon Bedrock Claude Sonnet 5.5",
    "description": "Test connector for Amazon Bedrock Claude Sonnet 5.5 with adaptive thinking",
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
        "max_tokens": 8000,
        "temperature": 1,
        "anthropic_version": "bedrock-2023-05-31",
        "model": "us.anthropic.claude-sonnet-5-5",
        "effort": "medium"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "headers": {
                "content-type": "application/json"
            },
            "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/model/${parameters.model}/invoke",
            "request_body": "{ \"anthropic_version\": \"${parameters.anthropic_version}\", \"max_tokens\": ${parameters.max_tokens}, \"temperature\": ${parameters.temperature}, \"messages\": ${parameters.messages}, \"system\": \"${parameters.system:-}\", \"thinking\": {\"type\": \"adaptive\"}, \"output_config\": {\"effort\": \"${parameters.effort}\"} }"
        }
    ]
}
```

If using AWS OpenSearch Service, you can provide an IAM role ARN that allows access to the Bedrock service.
Refer to this [AWS doc](https://docs.aws.amazon.com/opensearch-service/latest/developerguide/ml-amazon-connector.html)

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "Amazon Bedrock Claude Sonnet 5.5",
    "description": "Test connector for Amazon Bedrock Claude Sonnet 5.5 with adaptive thinking",
    "version": 1,
    "protocol": "aws_sigv4",
    "credential": {
        "roleArn": "<PLEASE ADD YOUR AWS ROLE ARN HERE>"
    },
    "parameters": {
        "region": "<PLEASE ADD YOUR AWS REGION HERE>",
        "service_name": "bedrock",
        "max_tokens": 8000,
        "temperature": 1,
        "anthropic_version": "bedrock-2023-05-31",
        "model": "us.anthropic.claude-sonnet-5-5",
        "effort": "medium"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "headers": {
                "content-type": "application/json"
            },
            "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/model/${parameters.model}/invoke",
            "request_body": "{ \"anthropic_version\": \"${parameters.anthropic_version}\", \"max_tokens\": ${parameters.max_tokens}, \"temperature\": ${parameters.temperature}, \"messages\": ${parameters.messages}, \"system\": \"${parameters.system:-}\", \"thinking\": {\"type\": \"adaptive\"}, \"output_config\": {\"effort\": \"${parameters.effort}\"} }"
        }
    ]
}
```

Sample response:

```json
{
    "connector_id": "EFbKgKIBMlBvKGu-gi0d"
}
```

### 3.2 Register model

```json
POST /_plugins/_ml/models/_register?deploy=true
{
    "name": "anthropic.claude-sonnet-5-5",
    "function_name": "remote",
    "description": "Claude Sonnet 5.5 model with adaptive thinking",
    "connector_id": "EFbKgKIBMlBvKGu-gi0d"
}
```

Sample response:

```json
{
    "task_id": "EVbKgKIBMlBvKGu-gi0_",
    "status": "CREATED",
    "model_id": "ElbKgKIBMlBvKGu-gi2X"
}
```

### 3.3 Test model inference

```json
POST /_plugins/_ml/models/ElbKgKIBMlBvKGu-gi2X/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "user",
        "content": [
          {
            "type": "text",
            "text": "How many states are in the USA?"
          }
        ]
      }
    ]
  }
}
```

For a simple question like this one, Claude may answer without a `thinking` content block, as `thinking_tokens` shows.

Sample response:

```json
{
    "inference_results": [{
        "output": [{
            "name": "response",
            "dataAsMap": {
                "model": "claude-sonnet-5-5",
                "id": "msg_bdrk_dhxbjs4s4havguqe4ykd4boh5zfpi3orhpuje4fdxxdfucib7ucq",
                "type": "message",
                "role": "assistant",
                "content": [{
                    "type": "text",
                    "text": "There are **50 states** in the United States of America.\n\nThe most recent additions were Alaska and Hawaii, which joined in 1959 as the 49th and 50th states. The U.S. also has a federal district (Washington, D.C.) and several territories, such as Puerto Rico, Guam, and the U.S. Virgin Islands, but these are not states."
                }],
                "container": null,
                "stop_reason": "end_turn",
                "stop_sequence": null,
                "stop_details": null,
                "usage": {
                    "input_tokens": 17,
                    "cache_creation_input_tokens": 0,
                    "cache_read_input_tokens": 0,
                    "cache_creation": {
                        "ephemeral_5m_input_tokens": 0,
                        "ephemeral_1h_input_tokens": 0
                    },
                    "output_tokens": 114,
                    "output_tokens_details": {
                        "thinking_tokens": 0
                    },
                    "service_tier": "standard"
                }
            }
        }],
        "status_code": 200
    }]
}
```
