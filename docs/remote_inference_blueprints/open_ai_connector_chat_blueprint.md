### OpenAI connector blueprint example for chat:

#### this blueprint is created from OpenAI doc: https://platform.openai.com/docs/api-reference/chat

#### Available models

| Model         | Model ID        | Notes                                            |
|---------------|-----------------|--------------------------------------------------|
| GPT-6.3 Astra | `gpt-6.3-astra` | Flagship model for complex reasoning and coding  |
| GPT-6.2 Sol   | `gpt-6.2-sol`   | Balances intelligence and cost, used in examples |
| GPT-6.1 Terra | `gpt-6.1-terra` | Fast and efficient                               |
| GPT-6 Luna    | `gpt-6-luna`    | Lowest cost, for high-volume tasks               |

The table lists the newest model in each GPT-6 tier. To use another model, set the `model` parameter to its model ID. See [OpenAI models](https://developers.openai.com/api/docs/models) for the full list.

> **Note:** `supports_structured_output: true` enables JSON schema enforcement for agentic memory fact extraction. See [connector action parameters](../tutorials/remote_inference.md#connector) for details.
```json
POST /_plugins/_ml/connectors/_create
{
  "name": "<YOUR CONNECTOR NAME>",
  "description": "<YOUR CONNECTOR DESCRIPTION>",
  "version": "<YOUR CONNECTOR VERSION>",
  "protocol": "http",
  "parameters": {
    "endpoint": "api.openai.com",
    "model": "gpt-6.2-sol"
  },
  "credential": {
    "openAI_key": "<PLEASE ADD YOUR OPENAI API KEY HERE>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://${parameters.endpoint}/v1/chat/completions",
      "supports_structured_output": true,
      "headers": {
        "Authorization": "Bearer ${credential.openAI_key}"
      },
      "request_body": "{ \"model\": \"${parameters.model}\", \"messages\": ${parameters.messages} }"
    }
  ]
}
```

#### Sample response
```json
{
  "connector_id": "XU5UiokBpXT9icfOM0vt"
}
```

### Corresponding Predict request example:

```json
POST /_plugins/_ml/models/<ENTER MODEL ID HERE>/_predict
{
  "parameters": {
    "messages": [
      {
        "role": "system",
        "content": "You are a helpful assistant."
      },
      {
        "role": "user",
        "content": "Hello!"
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
            "id": "chatcmpl-7g0QJH6nuFW94l8tDkJzxm0ntaPNd",
            "object": "chat.completion",
            "created": 1690245759,
            "model": "gpt-6.2-sol",
            "choices": [
              {
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "Hello! How can I assist you today?"
                },
                "finish_reason": "stop"
              }
            ],
            "usage": {
              "prompt_tokens": 19,
              "completion_tokens": 9,
              "total_tokens": 28
            }
          }
        }
      ]
    }
  ]
}
```
