# Scaleway connector standard blueprint example for embedding models

This blueprint demonstrates how to deploy embedding models from [Scaleway Generative APIs](https://www.scaleway.com/en/docs/generative-apis/), an OpenAI-compatible API, using the standard connector without pre- and post-processing functions.
This is recommended for OpenSearch version 2.14.0 and later to use the ML inference processor to handle input/output mapping.
Note that if using the legacy embedding approach with pre/post processing functions, please refer to the legacy blueprint: [Scaleway connector legacy blueprint example for embedding models](https://github.com/opensearch-project/ml-commons/blob/main/docs/remote_inference_blueprints/scaleway_connector_embedding_legacy_blueprint.md)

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

## 2. Create connector for Scaleway embedding model:

Refer to the Scaleway [Embeddings API reference](https://www.scaleway.com/en/developers/api/generative-apis/embeddings).

You need a Scaleway API key and your Scaleway Project ID. The API key must have one of the `GenerativeApisModelAccess`, `GenerativeApisFullAccess` or `AllProductsFullAccess` permission sets. You can find your Project ID in the Project settings of the Scaleway console. See [Using Generative APIs](https://www.scaleway.com/en/docs/generative-apis/api-cli/using-generative-apis/) for details.

You can use any embedding model from the [Scaleway model catalog](https://www.scaleway.com/en/docs/generative-apis/reference-content/model-catalog/) by setting its ID in the `model` parameter.

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "Scaleway Embeddings",
  "description": "Connector for Scaleway Generative APIs embedding models",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "project_id": "<YOUR SCALEWAY PROJECT ID>",
    "model": "qwen3-embedding-8b"
  },
  "credential": {
    "scaleway_key": "<YOUR SCALEWAY API KEY>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://api.scaleway.ai/${parameters.project_id}/v1/embeddings",
      "headers": {
        "Content-Type": "application/json",
        "Authorization": "Bearer ${credential.scaleway_key}"
      },
      "request_body": "{ \"input\": ${parameters.input}, \"model\": \"${parameters.model}\" }"
    }
  ]
}
```

Note: replace all `<placeholders>` with your own values, and keep the `${...}` syntax exactly as shown.

Sample response:
```json
{
  "connector_id": "AdywT6IB15Qzh7c-v30a"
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

Sample response:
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
  "name": "Scaleway embedding model",
  "function_name": "remote",
  "model_group_id": "-dyqT6IB15Qzh7c-QXxk",
  "description": "Scaleway Generative APIs embedding model",
  "connector_id": "AdywT6IB15Qzh7c-v30a"
}
```

Sample response:
```json
{
  "task_id": "AtyyT6IB15Qzh7c-YX0M",
  "status": "CREATED",
  "model_id": "A9yyT6IB15Qzh7c-YX1I"
}
```

## 5. Test model inference

```json
POST /_plugins/_ml/models/A9yyT6IB15Qzh7c-YX1I/_predict
{
  "parameters": {
    "input": ["What is the meaning of life?"]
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
            "id": "embd-c53a10ca-bf1f-4d65-8315-f94530bd4449",
            "object": "list",
            "created": 1796633458,
            "model": "qwen3-embedding-8b",
            "data": [
              {
                "index": 0,
                "object": "embedding",
                "embedding": [
                  0.03316209092736244,
                  0.012021257542073727,
                  -0.007639124523848295,
                  -0.009593319147825241,
                  ...
                ]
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

Note: `qwen3-embedding-8b` returns vectors with 4096 dimensions. When you create a `knn_vector` field for these embeddings, set its `dimension` to the vector size of the model you use.
