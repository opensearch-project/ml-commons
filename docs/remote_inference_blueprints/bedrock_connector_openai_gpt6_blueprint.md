# Bedrock connector blueprint example for OpenAI GPT-6 models

Amazon Bedrock offers OpenAI GPT-6 models. This blueprint shows how to use them with OpenSearch through the ML Commons connector APIs. The connector calls the OpenAI-compatible Chat Completions API on the `bedrock-runtime` endpoint, the same API as the [GPT-OSS blueprint](bedrock_connector_openai_gpt-oss_blueprint.md).

## Available models

| Model         | Inference profile ID      | Notes                                      |
|---------------|---------------------------|--------------------------------------------|
| GPT-6.2 Astra | `us.openai.gpt-6.2-astra` | Frontier model for complex, multistep work |
| GPT-6.2 Sol   | `us.openai.gpt-6.2-sol`   | Fast and versatile, used in the examples   |
| GPT-6.1 Terra | `us.openai.gpt-6.1-terra` | Balanced performance and cost              |
| GPT-6 Luna    | `us.openai.gpt-6-luna`    | Lowest cost, for high-volume tasks         |

The table lists the newest model in each GPT-6 tier. The same connector also works with earlier GPT-6 versions, such as GPT-6 Astra, GPT-6 Sol and GPT-6.1 Sol.

The examples below use GPT-6.2 Sol. To use another model, set the `bedrock_model_id` parameter to its inference profile ID.

**Notes**

1. The IDs above are US geographic cross-Region [inference profiles](https://docs.aws.amazon.com/bedrock/latest/userguide/inference-profiles-support.html). Set `region` to a source Region that the model card lists for the profile. Each model also has a `global.` profile. See the [OpenAI model cards](https://docs.aws.amazon.com/bedrock/latest/userguide/model-cards-openai.html) for other versions and Regions.
2. For the `us.` profiles above, the role or user that the connector uses needs `bedrock:InvokeModel` on the inference profile and on the foundation model in each Region that the profile routes to. `global.` profiles need different permissions. See [Prerequisites for inference profiles](https://docs.aws.amazon.com/bedrock/latest/userguide/inference-profiles-prereq.html). Some models, such as GPT-6.1 Terra and GPT-6 Luna, also need `bedrock:InvokeModel` on your account's default project, `arn:aws:bedrock:{region}:{account-id}:project/default`. Check the model card for each model.
3. To give the model a system prompt, add a message with the `system` role to `messages`, as the second example in step 4 shows.

## 1. Add connector endpoint to trusted URLs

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

## 2. Create connector

If you are using self-managed OpenSearch, you should supply AWS credentials:

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "Amazon Bedrock Connector: GPT-6.2 Sol",
  "description": "Connector to OpenAI GPT-6.2 Sol via Bedrock",
  "version": 1,
  "protocol": "aws_sigv4",
  "credential": {
    "access_key": "<PLEASE ADD YOUR AWS ACCESS KEY HERE>",
    "secret_key": "<PLEASE ADD YOUR AWS SECRET KEY HERE>",
    "session_token": "<PLEASE ADD YOUR AWS SESSION TOKEN HERE>"
  },
  "parameters": {
    "region": "<PLEASE ADD YOUR AWS REGION HERE>",
    "service_name": "bedrock",
    "bedrock_model_id": "us.openai.gpt-6.2-sol"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/openai/v1/chat/completions",
      "headers": {
        "content-type": "application/json",
        "x-amz-content-sha256": "required"
      },
      "request_body": "{ \"model\": \"${parameters.bedrock_model_id}\", \"messages\": ${parameters.messages}, \"stream\": false }"
    }
  ]
}
```

If you are using Amazon OpenSearch Service, you can provide an IAM role ARN that allows access to Amazon Bedrock. See the [Amazon OpenSearch Service documentation](https://docs.aws.amazon.com/opensearch-service/latest/developerguide/ml-amazon-connector.html).

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "Amazon Bedrock Connector: GPT-6.2 Sol",
  "description": "Connector to OpenAI GPT-6.2 Sol via Bedrock",
  "version": 1,
  "protocol": "aws_sigv4",
  "credential": {
    "roleArn": "<PLEASE ADD YOUR AWS ROLE ARN HERE>"
  },
  "parameters": {
    "region": "<PLEASE ADD YOUR AWS REGION HERE>",
    "service_name": "bedrock",
    "bedrock_model_id": "us.openai.gpt-6.2-sol"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://bedrock-runtime.${parameters.region}.amazonaws.com/openai/v1/chat/completions",
      "headers": {
        "content-type": "application/json",
        "x-amz-content-sha256": "required"
      },
      "request_body": "{ \"model\": \"${parameters.bedrock_model_id}\", \"messages\": ${parameters.messages}, \"stream\": false }"
    }
  ]
}
```

Sample response:

```json
{
  "connector_id": "WydugqIBb-X1XMrU2fOP"
}
```

## 3. Register model

```json
POST /_plugins/_ml/models/_register?deploy=true
{
  "name": "openai.gpt-6.2-sol",
  "function_name": "remote",
  "description": "OpenAI GPT-6.2 Sol via Bedrock",
  "connector_id": "WydugqIBb-X1XMrU2fOP"
}
```

Sample response:

```json
{
  "task_id": "XCdugqIBb-X1XMrU2fOx",
  "status": "CREATED",
  "model_id": "XSdugqIBb-X1XMrU2fPt"
}
```

## 4. Test model inference

```json
POST /_plugins/_ml/models/XSdugqIBb-X1XMrU2fPt/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "user",
        "content": "How many states are in the USA?"
      }
    ]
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
            "choices": [
              {
                "finish_reason": "stop",
                "index": 0,
                "message": {
                  "annotations": [],
                  "content": "The United States has 50 states.",
                  "refusal": null,
                  "role": "assistant"
                }
              }
            ],
            "created": 1797484632,
            "id": "chatcmpl-rcr7ptbrsvjjq6vqo4wev6n4ljew523m33nzyg6bdwes36fu3yiq",
            "model": "us.openai.gpt-6.2-sol",
            "object": "chat.completion",
            "service_tier": "default",
            "usage": {
              "completion_tokens": 11,
              "completion_tokens_details": {
                "accepted_prediction_tokens": 0,
                "audio_tokens": 0,
                "reasoning_tokens": 0,
                "rejected_prediction_tokens": 0
              },
              "prompt_tokens": 14,
              "prompt_tokens_details": {
                "audio_tokens": 0,
                "cache_write_tokens": 0,
                "cached_tokens": 0
              },
              "total_tokens": 25
            },
            "system_fingerprint": null
          }
        }
      ],
      "status_code": 200
    }
  ]
}
```

To give the model a system prompt, add a `system` message:

```json
POST /_plugins/_ml/models/XSdugqIBb-X1XMrU2fPt/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "system",
        "content": "Reply with only a number."
      },
      {
        "role": "user",
        "content": "How many states are in the USA?"
      }
    ]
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
            "choices": [
              {
                "finish_reason": "stop",
                "index": 0,
                "message": {
                  "annotations": [],
                  "content": "50",
                  "refusal": null,
                  "role": "assistant"
                }
              }
            ],
            "created": 1797484633,
            "id": "chatcmpl-yn4x7vpxofh2fbxfaz7m7uvmeokk7luz3p4j53t23foshk2r7pea",
            "model": "us.openai.gpt-6.2-sol",
            "object": "chat.completion",
            "service_tier": "default",
            "usage": {
              "completion_tokens": 4,
              "completion_tokens_details": {
                "accepted_prediction_tokens": 0,
                "audio_tokens": 0,
                "reasoning_tokens": 0,
                "rejected_prediction_tokens": 0
              },
              "prompt_tokens": 24,
              "prompt_tokens_details": {
                "audio_tokens": 0,
                "cache_write_tokens": 0,
                "cached_tokens": 0
              },
              "total_tokens": 28
            },
            "system_fingerprint": null
          }
        }
      ],
      "status_code": 200
    }
  ]
}
```
