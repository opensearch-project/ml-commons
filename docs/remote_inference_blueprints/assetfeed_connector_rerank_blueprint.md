# AssetFeed connector blueprint example for rerank model

This blueprint connects OpenSearch to the AssetFeed rerank API (`assetfeed/assetfeed-rerank-v1`). The endpoint takes a Cohere-style request and returns `results` with `index` and `relevance_score`, so the built-in `connector.pre_process.cohere.rerank` and `connector.post_process.cohere.rerank` functions are used.

Model details: [assetfeed.com/models/reranker](https://assetfeed.com/models/reranker). Create an API key at [assetfeed.com/api-keys](https://assetfeed.com/api-keys) (sign-in required).

API facts used in this blueprint:

- Endpoint: `POST https://api.assetfeed.com/api/v1/models/rerank`, header `Authorization: Bearer <key>`.
- Request: `model`, `query`, `documents` (list of strings), optional `top_n`.
- Response: `{"results": [{"index": 0, "relevance_score": 0.98}, ...]}`.
- Up to 100 documents per request; each document is truncated at 4096 tokens.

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
      "^https://api\\.assetfeed\\.com/api/v1/models/rerank$"
    ]
  }
}
```

## 1. Create connector for the AssetFeed rerank model

```json
POST /_plugins/_ml/connectors/_create
{
  "name": "AssetFeed rerank connector",
  "description": "Connector to the AssetFeed rerank API",
  "version": "1",
  "protocol": "http",
  "parameters": {
    "model": "assetfeed/assetfeed-rerank-v1"
  },
  "credential": {
    "assetfeed_key": "<PLEASE ADD YOUR ASSETFEED API KEY HERE>"
  },
  "actions": [
    {
      "action_type": "predict",
      "method": "POST",
      "url": "https://api.assetfeed.com/api/v1/models/rerank",
      "headers": {
        "Authorization": "Bearer ${credential.assetfeed_key}",
        "Content-Type": "application/json"
      },
      "request_body": "{ \"model\": \"${parameters.model}\", \"query\": \"${parameters.query}\", \"documents\": ${parameters.documents}, \"top_n\": ${parameters.top_n} }",
      "pre_process_function": "connector.pre_process.cohere.rerank",
      "post_process_function": "connector.post_process.cohere.rerank"
    }
  ]
}
```

For the AWS OpenSearch Service, replace the `credential` with `secretArn` and `roleArn` and use `${credential.secretArn.<YOUR ASSETFEED SECRET KEY IN SECRET MANAGER>}` in the `Authorization` header, as in the [embedding blueprint](assetfeed_connector_embedding_blueprint.md).

Sample response:
```json
{
  "connector_id": "OyB0josB2yd36FqHy3lO"
}
```

## 2. Register model & deploy model:

```json
POST /_plugins/_ml/models/_register?deploy=true
{
  "name": "AssetFeed rerank model",
  "function_name": "remote",
  "description": "assetfeed/assetfeed-rerank-v1",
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

## 3. Test model inference

`top_n` must equal the number of documents. The post-process function returns one `similarity` score per document, in input order.

```json
POST /_plugins/_ml/models/PSB1josB2yd36FqHAnl1/_predict
{
  "parameters": {
    "query": "Which fund saw Bitcoin inflows?",
    "documents": [
      "The central bank left its policy rate unchanged.",
      "Spot Bitcoin ETFs recorded net inflows for the third week in a row."
    ],
    "top_n": 2
  }
}
```

Response:
```json
{
  "inference_results": [
    {
      "output": [
        { "name": "similarity", "data_type": "FLOAT32", "shape": [1], "data": [ ... ] },
        { "name": "similarity", "data_type": "FLOAT32", "shape": [1], "data": [ ... ] }
      ],
      "status_code": 200
    }
  ]
}
```

## 4. Search pipeline with the rerank processor

```json
PUT /_search/pipeline/assetfeed_rerank_pipeline
{
  "description": "Rerank search results with AssetFeed",
  "response_processors": [
    {
      "rerank": {
        "ml_opensearch": {
          "model_id": "PSB1josB2yd36FqHAnl1"
        },
        "context": {
          "document_fields": [ "text" ]
        }
      }
    }
  ]
}
```

## 5. Search with reranking

The query text for the reranker is passed in `ext.rerank.query_context`. Set `size` to the number of documents to rerank (up to 100).

```json
GET /assetfeed-docs/_search?search_pipeline=assetfeed_rerank_pipeline
{
  "query": {
    "match": { "text": "Bitcoin inflows" }
  },
  "size": 10,
  "ext": {
    "rerank": {
      "query_context": {
        "query_text": "Which fund saw Bitcoin inflows?"
      }
    }
  }
}
```

The index `assetfeed-docs` is the one created in the [embedding blueprint](assetfeed_connector_embedding_blueprint.md); any index with a `text` field works.
