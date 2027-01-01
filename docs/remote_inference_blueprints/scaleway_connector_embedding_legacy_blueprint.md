# Scaleway connector legacy blueprint example for embedding models

This blueprint demonstrates how to deploy embedding models from [Scaleway Generative APIs](https://www.scaleway.com/en/docs/generative-apis/), an OpenAI-compatible API, using the built-in OpenAI pre- and post-processing functions. With these functions, you can use the model directly in a `text_embedding` ingest processor and in `neural` queries.

For OpenSearch 2.14.0 and later, you can also use the ML inference processor to handle input/output mapping. In that case, refer to the standard blueprint: [Scaleway connector standard blueprint example for embedding models](https://github.com/opensearch-project/ml-commons/blob/main/docs/remote_inference_blueprints/standard_blueprints/scaleway_connector_embedding_standard_blueprint.md)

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
      "request_body": "{ \"input\": ${parameters.input}, \"model\": \"${parameters.model}\" }",
      "pre_process_function": "connector.pre_process.openai.embedding",
      "post_process_function": "connector.post_process.openai.embedding"
    }
  ]
}
```

Note: replace all `<placeholders>` with your own values, and keep the `${...}` syntax exactly as shown.

#### Sample response
```json
{
  "connector_id": "e9PkNqIBWPCW6yAGVF1Y"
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
  "name": "Scaleway embedding model",
  "function_name": "remote",
  "model_group_id": "-dyqT6IB15Qzh7c-QXxk",
  "description": "Scaleway Generative APIs embedding model",
  "connector_id": "e9PkNqIBWPCW6yAGVF1Y"
}
```

#### Sample response
```json
{
  "task_id": "fdPlNqIBWPCW6yAGd12R",
  "status": "CREATED",
  "model_id": "ftPlNqIBWPCW6yAGd122"
}
```

## 5. Test model inference

```json
POST /_plugins/_ml/models/ftPlNqIBWPCW6yAGd122/_predict
{
  "parameters": {
    "input": [ "What is the meaning of life?" ]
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
          "name": "sentence_embedding",
          "data_type": "FLOAT32",
          "shape": [
            4096
          ],
          "data": [
            0.03316209092736244,
            0.012021257542073727,
            -0.007639124523848295,
            -0.009593319147825241,
            ...
          ]
        }
      ],
      "status_code": 200
    }
  ]
}
```

Note: `qwen3-embedding-8b` returns vectors with 4096 dimensions. When you create a `knn_vector` field for these embeddings, set its `dimension` to the vector size of the model you use.
