# Nodecode Cyber v1 connector blueprint example for chat

This blueprint integrates [Nodecode Cyber v1](https://nodecode.ai/cyber) (`nodecode-cyber-v1`), an OpenAI-compatible chat completions API, for question-answering and agentic workflows. Adapt and extend this blueprint as needed for your specific use case.

> **Note:** `supports_structured_output: true` enables JSON schema enforcement for agentic memory fact extraction. See [connector action parameters](../tutorials/remote_inference.md#connector) for details.

## 1. Add connector endpoint to trusted URLs:

```json
PUT /_cluster/settings
{
    "persistent": {
        "plugins.ml_commons.trusted_connector_endpoints_regex": [
          "^https://api\\.nodecode\\.ai/.*$"
        ]
    }
}
```

Note: this setting replaces the default list of trusted endpoints. If you also use other connectors, include their endpoint patterns in the list.

## 2. Create connector for Nodecode Cyber v1 chat:

Refer to the [Nodecode Cyber v1 documentation](https://nodecode.ai/docs/cyber). Create an API key (starting with `sk-nc-`) at [nodecode.ai/account/keys](https://nodecode.ai/account/keys).

You can use `nodecode-cyber-v1` or any other chat model returned by `GET https://api.nodecode.ai/v1/models` (such as `nodecode-decide-v1`) by setting its ID in the `model` parameter.

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "Nodecode Cyber v1 Chat",
  "description": "Connector for Nodecode Cyber v1 chat model",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "endpoint": "api.nodecode.ai",
    "model": "nodecode-cyber-v1"
  },
  "credential": {
    "nodecode_key": "<PLEASE ADD YOUR NODECODE API KEY HERE>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://${parameters.endpoint}/v1/chat/completions",
      "supports_structured_output": true,
      "headers": {
        "Content-Type": "application/json",
        "Authorization": "Bearer ${credential.nodecode_key}"
      },
      "request_body": "{ \"model\": \"${parameters.model}\", \"messages\": ${parameters.messages} }"
    }
  ]
}
```

Note: replace `<PLEASE ADD YOUR NODECODE API KEY HERE>` with your own API key, and keep the `${...}` placeholders as shown.

#### Sample response
```json
{
  "connector_id": "54MKYKIBuOlH_hf0Fwyw"
}
```

## 3. Create model group:

```json
POST /_plugins/_ml/model_groups/_register
{
    "name": "nodecode_model_group",
    "description": "A model group for Nodecode models"
}
```

#### Sample response
```json
{
  "model_group_id": "6YMKYKIBuOlH_hf0Fwz5",
  "status": "CREATED"
}
```

## 4. Register model to model group & deploy model:

```json
POST /_plugins/_ml/models/_register?deploy=true
{
  "name": "Nodecode Cyber v1 chat model",
  "function_name": "remote",
  "model_group_id": "6YMKYKIBuOlH_hf0Fwz5",
  "description": "Nodecode Cyber v1 chat model",
  "connector_id": "54MKYKIBuOlH_hf0Fwyw"
}
```

#### Sample response
```json
{
  "task_id": "64MKYKIBuOlH_hf0GAxM",
  "status": "CREATED",
  "model_id": "7YMKYKIBuOlH_hf0GAyl"
}
```

## 5. Test model inference

```json
POST /_plugins/_ml/models/7YMKYKIBuOlH_hf0GAyl/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "system",
        "content": "You are a helpful assistant."
      },
      {
        "role": "user",
        "content": "What is OpenSearch in one sentence?"
      }
    ]
  }
}
```

#### Sample response
```json
{
  "inference_results": [
    {
      "output": [
        {
          "name": "response",
          "dataAsMap": {
            "id": "chatcmpl-bb35cac51e01652c",
            "object": "chat.completion",
            "created": 1796907606,
            "model": "nodecode-cyber-v1",
            "choices": [
              {
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "OpenSearch is an open-source search and analytics suite, originally forked from Elasticsearch, used for full-text search, log analytics, and observability."
                },
                "finish_reason": "stop"
              }
            ],
            "usage": {
              "prompt_tokens": 44,
              "completion_tokens": 97,
              "total_tokens": 141
            }
          }
        }
      ],
      "status_code": 200
    }
  ]
}
```
