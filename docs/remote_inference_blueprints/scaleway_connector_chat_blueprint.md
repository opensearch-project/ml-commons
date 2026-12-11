# Scaleway connector blueprint example for chat

This blueprint integrates chat models from [Scaleway Generative APIs](https://www.scaleway.com/en/docs/generative-apis/), an OpenAI-compatible API, for question-answering capabilities. Adapt and extend this blueprint as needed for your specific use case.

> **Note:** `supports_structured_output: true` enables JSON schema enforcement for agentic memory fact extraction. See [connector action parameters](../tutorials/remote_inference.md#connector) for details. Scaleway Generative APIs support [structured outputs](https://www.scaleway.com/en/docs/generative-apis/how-to/use-structured-outputs/) with `response_format`.

## 1. Add connector endpoint to trusted URLs:

```json
PUT /_cluster/settings
{
    "persistent": {
        "plugins.ml_commons.trusted_connector_endpoints_regex": [
          "^https://api\\.scaleway\\.ai/.*$"
        ]
    }
}
```

Note: this setting replaces the default list of trusted endpoints. If you also use other connectors, add their endpoints to the list.

## 2. Create connector for Scaleway chat:

Refer to the Scaleway [Chat Completions API reference](https://www.scaleway.com/en/developers/api/generative-apis/chat-completions).

You need a Scaleway API key and your Scaleway Project ID. The API key must have one of the `GenerativeApisModelAccess`, `GenerativeApisFullAccess` or `AllProductsFullAccess` permission sets. You can find your Project ID in the Project settings of the Scaleway console. See [Using Generative APIs](https://www.scaleway.com/en/docs/generative-apis/api-cli/using-generative-apis/) for details.

You can use any chat model from the [Scaleway model catalog](https://www.scaleway.com/en/docs/generative-apis/reference-content/model-catalog/) by setting its ID in the `model` parameter.

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "Scaleway Chat",
  "description": "Connector for Scaleway Generative APIs chat models",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "project_id": "<YOUR SCALEWAY PROJECT ID>",
    "model": "qwen3.8-27b"
  },
  "credential": {
    "scaleway_key": "<YOUR SCALEWAY API KEY>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://api.scaleway.ai/${parameters.project_id}/v1/chat/completions",
      "supports_structured_output": true,
      "headers": {
        "Content-Type": "application/json",
        "Authorization": "Bearer ${credential.scaleway_key}"
      },
      "request_body": "{ \"model\": \"${parameters.model}\", \"messages\": ${parameters.messages} }"
    }
  ]
}
```

Note: replace all `<placeholders>` with your own values, and keep the `${...}` syntax exactly as shown.

#### Sample response
```json
{
  "connector_id": "-tysT6IB15Qzh7c-6Hxd"
}
```

## 3. Create model group:

```json
POST /_plugins/_ml/model_groups/_register
{
    "name": "scaleway_model_group",
    "description": "A model group for Scaleway Generative APIs models"
}
```

#### Sample response
```json
{
  "model_group_id": "-dyqT6IB15Qzh7c-QXxk",
  "status": "CREATED"
}
```

## 4. Register model to model group & deploy model:

```json
POST /_plugins/_ml/models/_register?deploy=true
{
  "name": "Scaleway chat model",
  "function_name": "remote",
  "model_group_id": "-dyqT6IB15Qzh7c-QXxk",
  "description": "Scaleway Generative APIs chat model",
  "connector_id": "-tysT6IB15Qzh7c-6Hxd"
}
```

#### Sample response
```json
{
  "task_id": "_tyuT6IB15Qzh7c-D3y7",
  "status": "CREATED",
  "model_id": "_9yuT6IB15Qzh7c-D3z2"
}
```

## 5. Test model inference

```json
POST /_plugins/_ml/models/_9yuT6IB15Qzh7c-D3z2/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "system",
        "content": "You are a helpful assistant."
      },
      {
        "role": "user",
        "content": "Say hello in French."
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
            "object": "chat.completion",
            "model": "qwen3.8-27b",
            "choices": [
              {
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "\n\nBonjour !"
                },
                "finish_reason": "stop"
              }
            ],
            ...
          }
        }
      ],
      "status_code": 200
    }
  ]
}
```
