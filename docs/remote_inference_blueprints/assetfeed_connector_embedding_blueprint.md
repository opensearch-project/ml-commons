# AssetFeed connector blueprint example for embedding model

This blueprint connects OpenSearch to the AssetFeed embeddings API (`assetfeed/assetfeed-embed-v1.3`). The endpoint accepts and returns the OpenAI embeddings format, so the built-in `connector.pre_process.openai.embedding` and `connector.post_process.openai.embedding` functions are used.

Model details: [assetfeed.com/models/embeddings](https://assetfeed.com/models/embeddings). Create an API key at [assetfeed.com/api-keys](https://assetfeed.com/api-keys) (sign-in required).

API facts used in this blueprint:

- Endpoint: `POST https://api.assetfeed.com/api/v1/models/embeddings`, header `Authorization: Bearer <key>`.
- Request: `model`, `input`, and optional `dimensions`, `encoding_format`, `input_type`.
- `dimensions`: `768` (default), `512` or `256`.
- `input_type`: `query` or `document`. Queries are truncated at 512 tokens, documents at 1024 tokens.
- Up to 64 inputs per request.

## 0. Add the endpoint to the trusted endpoints

First read the effective setting, including defaults:

```json
GET /_cluster/settings?include_defaults=true
```

`plugins.ml_commons.trusted_connector_endpoints_regex` is a list setting. Updating it replaces the entire list, so keep **every** existing pattern (including defaults and custom patterns for other providers) when adding the AssetFeed endpoint. For example, if the current list contains `"<existing-pattern>"`, send both entries in the `PUT` below. Replace that placeholder with all actual existing patterns, or remove it if the list is empty.

```json
PUT /_cluster/settings
{
  "persistent": {
    "plugins.ml_commons.trusted_connector_endpoints_regex": [
      "<existing-pattern>",
      "^https://api\\.assetfeed\\.com/api/v1/models/embeddings$"
    ]
  }
}
```

## 1. Create connector for the AssetFeed embedding model

If you are using self-managed OpenSearch, supply the AssetFeed API key in the connector credential:

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "AssetFeed embedding connector (document)",
  "description": "Connector to the AssetFeed embeddings API",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "model": "assetfeed/assetfeed-embed-v1.3",
    "dimensions": 768,
    "input_type": "document"
  },
  "credential": {
    "assetfeed_key": "<PLEASE ADD YOUR ASSETFEED API KEY HERE>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://api.assetfeed.com/api/v1/models/embeddings",
      "headers": {
        "Authorization": "Bearer ${credential.assetfeed_key}",
        "Content-Type": "application/json"
      },
      "request_body": "{ \"input\": ${parameters.input}, \"model\": \"${parameters.model}\", \"dimensions\": ${parameters.dimensions}, \"input_type\": \"${parameters.input_type}\" }",
      "pre_process_function": "connector.pre_process.openai.embedding",
      "post_process_function": "connector.post_process.openai.embedding"
    }
  ]
}
```

If you are using the AWS OpenSearch Service, you can provide a Secret ARN and an IAM role ARN that allows access to the secret.
Refer to this [AWS doc](https://docs.aws.amazon.com/opensearch-service/latest/developerguide/ml-external-connector.html).

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "AssetFeed embedding connector (document)",
  "description": "Connector to the AssetFeed embeddings API",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "model": "assetfeed/assetfeed-embed-v1.3",
    "dimensions": 768,
    "input_type": "document"
  },
  "credential": {
    "secretArn": "<YOUR SECRET ARN>",
    "roleArn": "<YOUR IAM ROLE ARN>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://api.assetfeed.com/api/v1/models/embeddings",
      "headers": {
        "Authorization": "Bearer ${credential.secretArn.<YOUR ASSETFEED SECRET KEY IN SECRET MANAGER>}",
        "Content-Type": "application/json"
      },
      "request_body": "{ \"input\": ${parameters.input}, \"model\": \"${parameters.model}\", \"dimensions\": ${parameters.dimensions}, \"input_type\": \"${parameters.input_type}\" }",
      "pre_process_function": "connector.pre_process.openai.embedding",
      "post_process_function": "connector.post_process.openai.embedding"
    }
  ]
}
```

Sample response:
```json
{
  "connector_id": "OyB0josB2yd36FqHy3lO"
}
```

### Dimensions

Set `dimensions` in the connector `parameters` to `768`, `512` or `256`. The `knn_vector` field in the index (step 6) must use the same value.

### Input type

A connector sends one `input_type`. The main path uses two connectors and two models created from the same endpoint: the connector above sends `"input_type": "document"` and is used by the ingest pipeline, and a second connector sends `"input_type": "query"` and is used at search time (step 7).

Create the query connector with the same request as above, changing the name and `input_type` (keep `dimensions` identical, otherwise query and document vectors have different lengths and cannot be compared):

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "AssetFeed embedding connector (query)",
  "description": "Connector to the AssetFeed embeddings API",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "model": "assetfeed/assetfeed-embed-v1.3",
    "dimensions": 768,
    "input_type": "query"
  },
  "credential": {
    "assetfeed_key": "<PLEASE ADD YOUR ASSETFEED API KEY HERE>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://api.assetfeed.com/api/v1/models/embeddings",
      "headers": {
        "Authorization": "Bearer ${credential.assetfeed_key}",
        "Content-Type": "application/json"
      },
      "request_body": "{ \"input\": ${parameters.input}, \"model\": \"${parameters.model}\", \"dimensions\": ${parameters.dimensions}, \"input_type\": \"${parameters.input_type}\" }",
      "pre_process_function": "connector.pre_process.openai.embedding",
      "post_process_function": "connector.post_process.openai.embedding"
    }
  ]
}
```

The response has the same shape as above, with a different `connector_id`. On Amazon OpenSearch Service, use the `secretArn` / `roleArn` credential and header from the second example instead.

**Shortcut:** if you do not need query-specific embeddings, skip the query connector and the query model. Create only the document connector and model, and use that model in step 7 as well. Queries are then embedded with `input_type` `document`, which is the API default.

## 2. Create model group:

```json
POST /_plugins/_ml/model_groups/_register
{
  "name": "remote_model_group",
  "description": "This is an example description"
}
```

Sample response:
```json
{
  "model_group_id": "TWR0josByE8GuSOJ629m",
  "status": "CREATED"
}
```

## 3. Register models to model group & deploy models:

Register the document model first. The query model is registered in the same way, with the query connector.

```json
POST /_plugins/_ml/models/_register?deploy=true
{
  "name": "AssetFeed embedding model (document)",
  "function_name": "remote",
  "model_group_id": "TWR0josByE8GuSOJ629m",
  "description": "assetfeed/assetfeed-embed-v1.3, input_type document",
  "connector_id": "OyB0josB2yd36FqHy3lO"
}
```

Sample response:
```json
{
  "task_id": "PCB1josB2yd36FqHAXk9",
  "status": "CREATED",
  "model_id": "PSB1josB2yd36FqHAnl1"
}
```

If the model is not deployed yet, deploy it. In this demo the document model id is `PSB1josB2yd36FqHAnl1`:
```json
POST /_plugins/_ml/models/PSB1josB2yd36FqHAnl1/_deploy
```

Register and deploy the query model with the `connector_id` of the query connector. The response has the same shape as above, with its own `model_id`:

```json
POST /_plugins/_ml/models/_register?deploy=true
{
  "name": "AssetFeed embedding model (query)",
  "function_name": "remote",
  "model_group_id": "TWR0josByE8GuSOJ629m",
  "description": "assetfeed/assetfeed-embed-v1.3, input_type query",
  "connector_id": "<QUERY CONNECTOR ID>"
}
```

## 4. Test model inference

```json
POST /_plugins/_ml/models/PSB1josB2yd36FqHAnl1/_predict
{
  "parameters": {
    "input": [ "Bitcoin ETF inflows rose last week" ]
  }
}
```

Response:
```json
{
  "inference_results": [
    {
      "output": [
        {
          "name": "sentence_embedding",
          "data_type": "FLOAT32",
          "shape": [
            768
          ],
          "data": [
            ...
          ]
        }
      ],
      "status_code": 200
    }
  ]
}
```

The `shape` follows `dimensions`. To override the connector defaults for one call, pass them in `parameters`:

```json
POST /_plugins/_ml/models/PSB1josB2yd36FqHAnl1/_predict
{
  "parameters": {
    "input": [ "Bitcoin ETF inflows rose last week" ],
    "dimensions": 256
  }
}
```

## 5. Ingest pipeline

The pipeline uses the document model.

```json
PUT /_ingest/pipeline/assetfeed-embedding-pipeline
{
  "description": "Embed the text field with AssetFeed",
  "processors": [
    {
      "text_embedding": {
        "model_id": "PSB1josB2yd36FqHAnl1",
        "field_map": {
          "text": "text_embedding"
        }
      }
    }
  ]
}
```

## 6. Create a k-NN index and ingest documents

```json
PUT /assetfeed-docs
{
  "settings": {
    "index.knn": true,
    "default_pipeline": "assetfeed-embedding-pipeline"
  },
  "mappings": {
    "properties": {
      "text": { "type": "text" },
      "text_embedding": {
        "type": "knn_vector",
        "dimension": 768,
        "method": {
          "name": "hnsw",
          "space_type": "cosinesimil",
          "engine": "lucene"
        }
      }
    }
  }
}
```

```json
POST /_bulk
{ "index": { "_index": "assetfeed-docs", "_id": "1" } }
{ "text": "Spot Bitcoin ETFs recorded net inflows for the third week in a row." }
{ "index": { "_index": "assetfeed-docs", "_id": "2" } }
{ "text": "The central bank left its policy rate unchanged." }
```

## 7. Neural search

Neural search embeds the query text with the model given in `model_id`. Use the query model from step 3, so the query is sent with `input_type: "query"`. The documents were embedded by the document model in the ingest pipeline (step 5).

```json
GET /assetfeed-docs/_search
{
  "query": {
    "neural": {
      "text_embedding": {
        "query_text": "crypto fund inflows",
        "model_id": "<QUERY MODEL ID>",
        "k": 5
      }
    }
  }
}
```
