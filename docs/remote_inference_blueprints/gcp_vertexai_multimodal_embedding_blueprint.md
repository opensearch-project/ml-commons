# GCP Vertex AI Multimodal Embedding Connector Blueprint

This blueprint connects OpenSearch to the Vertex AI `multimodalembedding@001` model, which embeds
text and images into the same 1408-dimensional vector space. With neural search, a text query
finds matching images and an image query finds similar images.

It uses the `google_cloud` connector protocol (OpenSearch 3.9.0 and later), which mints and
refreshes GCP OAuth2 access tokens from a service account key. You do **not** supply an access
token or an `Authorization` header. For the ADC / Workload Identity credential mode, see the
[embedding blueprint](./gcp_vertexai_embedding_blueprint.md#option-b--adc--workload-identity-mode).

The connector uses Painless pre- and post-process functions, because Vertex AI takes text and
image as fields of one `instances` entry and returns separate `textEmbedding` and
`imageEmbedding` vectors.

## 1. Enable the connector and check trusted endpoints

The `google_cloud` connector is opt-in, and creating it fails with `403` until it is enabled. From
3.10 the Vertex AI host is already covered by the default
`plugins.ml_commons.trusted_connector_endpoints_regex`, so this is all that is needed:

```json
PUT /_cluster/settings
{
    "persistent": {
        "plugins.ml_commons.connector.vertexai_enabled": true
    }
}
```

On 3.9, or if that regex setting has been overridden, a Vertex AI pattern is needed too. It is a
list setting and a `PUT` replaces it, so read it first and send every pattern back, otherwise the
other providers in the cluster stop working:

```json
GET /_cluster/settings?include_defaults=true&filter_path=**.trusted_connector_endpoints_regex
```

```json
PUT /_cluster/settings
{
    "persistent": {
        "plugins.ml_commons.connector.vertexai_enabled": true,
        "plugins.ml_commons.trusted_connector_endpoints_regex": [
            "REPLACE THIS LINE WITH EVERY PATTERN FROM THE RESPONSE ABOVE",
            "^https://([a-z0-9][a-z0-9-]*-)?aiplatform\\.googleapis\\.com/.*$"
        ]
    }
}
```

## 2. Create the connector

The service account needs the `roles/aiplatform.user` role (or another role with
`aiplatform.endpoints.predict`) in the project. Take `client_email` and `private_key` from its
JSON key file.

```json
POST /_plugins/_ml/connectors/_create
{
    "name": "GCP Vertex AI Connector: multimodal embedding",
    "description": "Vertex AI multimodal (text and image) embedding connector",
    "version": 1,
    "protocol": "google_cloud",
    "parameters": {
        "project_id": "<YOUR_PROJECT_ID>",
        "location": "us-central1",
        "model": "multimodalembedding@001",
        "scopes": "https://www.googleapis.com/auth/cloud-platform",
        "input_docs_processed_step_size": 2
    },
    "credential": {
        "private_key": "<YOUR_SERVICE_ACCOUNT_PRIVATE_KEY>",
        "client_email": "<YOUR_SERVICE_ACCOUNT_CLIENT_EMAIL>",
        "token_uri": "https://oauth2.googleapis.com/token"
    },
    "actions": [
        {
            "action_type": "predict",
            "method": "POST",
            "url": "https://${parameters.location}-aiplatform.googleapis.com/v1/projects/${parameters.project_id}/locations/${parameters.location}/publishers/google/models/${parameters.model}:predict",
            "headers": {
                "Content-Type": "application/json"
            },
            "request_body": "{\"instances\":[${parameters.instance}]}",
            "pre_process_function": "String t = params.text_docs.length > 0 ? params.text_docs[0] : null; String i = params.text_docs.length > 1 ? params.text_docs[1] : null; StringBuilder b = new StringBuilder('{'); if (t != null) { b.append('\"text\":\"').append(t).append('\"'); } if (i != null) { if (t != null) { b.append(','); } b.append('\"image\":{\"bytesBase64Encoded\":\"').append(i).append('\"}'); } b.append('}'); return '{\"parameters\":{\"instance\":' + b.toString() + '}}';",
            "post_process_function": "def p = params.predictions[0]; def v = p.imageEmbedding != null ? p.imageEmbedding : p.textEmbedding; if (v == null || v.length == 0) { return null; } return '{\"name\":\"sentence_embedding\",\"data_type\":\"FLOAT32\",\"shape\":[' + v.length + '],\"data\":' + v + '}';"
        }
    ]
}
```

How the functions work:

- **`input_docs_processed_step_size: 2`** is required. Neural search sends a document's text as
  `text_docs[0]` and its image as `text_docs[1]`. Without this parameter, each entry of
  `text_docs` is sent to Vertex AI in a separate request, and the image arrives as text.
- **Pre-process.** Vertex AI rejects a `null` text or image, so the script builds the `instances`
  entry with only the fields that are present. ML Commons JSON-escapes `text_docs` before the
  script runs, so the script must not escape the text again. The resulting JSON object is
  inserted into `request_body` as it is.
- **Post-process.** The script returns the image vector when the response has one, otherwise the
  text vector. Documents indexed with an image are therefore embedded by their image, and text
  queries by their text.

Sample response:

```json
{
    "connector_id": "<CONNECTOR_ID>"
}
```

## 3. Create a model group

```json
POST /_plugins/_ml/model_groups/_register
{
    "name": "vertexai_model_group",
    "description": "Model group for GCP Vertex AI models"
}
```

## 4. Register the model

```json
POST /_plugins/_ml/models/_register
{
    "name": "Vertex AI multimodal embedding model",
    "function_name": "remote",
    "model_group_id": "<MODEL_GROUP_ID>",
    "description": "Vertex AI multimodalembedding@001",
    "connector_id": "<CONNECTOR_ID>"
}
```

## 5. Deploy the model

```json
POST /_plugins/_ml/models/<MODEL_ID>/_deploy
```

## 6. Test inference

Text embedding:

```json
POST /_plugins/_ml/_predict/text_embedding/<MODEL_ID>
{
    "text_docs": ["a red circle"]
}
```

Image embedding, with the image passed directly as the `instance` parameter:

```json
POST /_plugins/_ml/models/<MODEL_ID>/_predict
{
    "parameters": {
        "instance": {
            "image": {
                "bytesBase64Encoded": "<BASE64_ENCODED_IMAGE>"
            }
        }
    }
}
```

Sample response for both:

```json
{
    "inference_results": [
        {
            "output": [
                {
                    "name": "sentence_embedding",
                    "data_type": "FLOAT32",
                    "shape": [
                        1408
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

## 7. Use the model for multimodal search

### Create an ingest pipeline

The `text_image_embedding` processor embeds the `image` field of each document. Mapping only the
image means each document is embedded by its pixels alone.

```json
PUT /_ingest/pipeline/vertexai-multimodal
{
    "processors": [
        {
            "text_image_embedding": {
                "model_id": "<MODEL_ID>",
                "embedding": "vector",
                "field_map": {
                    "image": "image"
                }
            }
        }
    ]
}
```

### Create an index

The vector dimension is 1408.

```json
PUT /images
{
    "settings": {
        "index.knn": true,
        "default_pipeline": "vertexai-multimodal"
    },
    "mappings": {
        "properties": {
            "name": {
                "type": "keyword"
            },
            "image": {
                "type": "binary"
            },
            "vector": {
                "type": "knn_vector",
                "dimension": 1408,
                "method": {
                    "name": "hnsw",
                    "engine": "lucene",
                    "space_type": "cosinesimil"
                }
            }
        }
    }
}
```

### Ingest images

```json
PUT /images/_doc/1
{
    "name": "red-circle",
    "image": "<BASE64_ENCODED_IMAGE>"
}
```

### Search with text

```json
POST /images/_search
{
    "_source": ["name"],
    "query": {
        "neural": {
            "vector": {
                "query_text": "a red circle",
                "model_id": "<MODEL_ID>",
                "k": 5
            }
        }
    }
}
```

### Search with an image

```json
POST /images/_search
{
    "_source": ["name"],
    "query": {
        "neural": {
            "vector": {
                "query_image": "<BASE64_ENCODED_IMAGE>",
                "model_id": "<MODEL_ID>",
                "k": 5
            }
        }
    }
}
```

## Limits

- Text is English only. The model embeds only the first 32 tokens (about 32 words) and drops the
  rest without an error. Vertex AI rejects text longer than 1024 characters.
- Images can be BMP, GIF, JPEG or PNG, up to 20 MB. See the
  [Vertex AI multimodal embeddings limits](https://docs.cloud.google.com/gemini/platform/models/embeddings/get-multimodal-embeddings#use-multimodal).
- Each document gets one vector. To search an image's description as well, add a second vector
  field and embed the text separately.
- Send one text per request. Because the step size pairs consecutive `text_docs` entries as
  (text, image), a `_predict/text_embedding` call with several `text_docs`, or a `text_embedding`
  processor that maps more than one field, sends the second entry as the image, and Vertex AI
  rejects it with `400 Invalid input image string`. Use a separate processor for each text field.

For troubleshooting, see the [Gemini blueprint](./gcp_vertexai_gemini_blueprint.md#troubleshooting).
