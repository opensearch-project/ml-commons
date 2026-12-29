# GCP Vertex AI Gemini Embedding 2 Connector Blueprint

This blueprint connects OpenSearch to the Vertex AI `gemini-embedding-2` model, which embeds text
and images into one vector space. With neural search, a text query finds matching images and an
image query finds similar images. Google lists `multimodalembedding@001` for retirement on
April 1, 2027 (see the [model versions](https://docs.cloud.google.com/gemini/platform/models/model-versions)
page); `gemini-embedding-2` covers the same text and image search use cases.

It uses the `google_cloud` connector protocol (OpenSearch 3.9.0 and later), which mints and
refreshes GCP OAuth2 access tokens from a service account key. You do **not** supply an access
token or an `Authorization` header. For the ADC / Workload Identity credential mode, see the
[embedding blueprint](./gcp_vertexai_embedding_blueprint.md#option-b--adc--workload-identity-mode).

The model's `embedContent` API takes the text and image as parts of one `content` object and
returns one vector, so the connector uses Painless pre- and post-process functions.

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

If your OpenSearch provider blocks `_cluster/settings`, set
`plugins.ml_commons.connector.vertexai_enabled` through the provider's configuration instead.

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
    "name": "GCP Vertex AI Connector: Gemini Embedding 2",
    "description": "Vertex AI gemini-embedding-2 text and image embedding connector",
    "version": 1,
    "protocol": "google_cloud",
    "parameters": {
        "project_id": "<YOUR_PROJECT_ID>",
        "location": "global",
        "model": "gemini-embedding-2",
        "scopes": "https://www.googleapis.com/auth/cloud-platform",
        "input_docs_processed_step_size": 2,
        "text_prefix": "task: search result | query: ",
        "output_dimensionality": 1536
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
            "url": "https://aiplatform.googleapis.com/v1/projects/${parameters.project_id}/locations/${parameters.location}/publishers/google/models/${parameters.model}:embedContent",
            "headers": {
                "Content-Type": "application/json"
            },
            "request_body": "{\"content\": ${parameters.content}, \"outputDimensionality\": ${parameters.output_dimensionality}}",
            "pre_process_function": "String p = ${parameters.text_prefix}; String t = params.text_docs.length > 0 ? params.text_docs[0] : null; String i = params.text_docs.length > 1 ? params.text_docs[1] : null; StringBuilder b = new StringBuilder('{\"parts\":['); if (t != null) { b.append('{\"text\":\"').append(p).append(t).append('\"}'); } if (i != null) { String m = i.startsWith('iVBOR') ? 'image/png' : i.startsWith('/9j/') ? 'image/jpeg' : i.startsWith('UklGR') ? 'image/webp' : i.startsWith('Qk') ? 'image/bmp' : null; if (m == null) { throw new IllegalArgumentException('Unsupported image format: send PNG, JPEG, WebP or BMP'); } if (t != null) { b.append(','); } b.append('{\"inline_data\":{\"mime_type\":\"').append(m).append('\",\"data\":\"').append(i).append('\"}}'); } b.append(']}'); return '{\"parameters\":{\"content\":' + b.toString() + '}}';",
            "post_process_function": "def v = params.embedding.values; if (v == null || v.length == 0) { return null; } return '{\"name\":\"sentence_embedding\",\"data_type\":\"FLOAT32\",\"shape\":[' + v.length + '],\"data\":' + v + '}';"
        }
    ]
}
```

| Parameter | Description |
|---|---|
| `location` | `global` (the model's quotas are global). |
| `input_docs_processed_step_size` | Must be `2`, so a document's text and image go in one request. |
| `text_prefix` | Put in front of every text input. The model does not accept a task type; Google puts the task in the text instead. The default suits search queries. Must not contain `"`, `\`, line breaks or tabs. |
| `output_dimensionality` | Vector size, 128 to 3072. Google recommends 128, 768 or 1536. Must equal the index's `dimension` (section 7). Fixed for the life of an index: changing it means a new connector, a new index and re-embedding. |

How the functions work:

- **Pre-process.** Neural search sends a document's text as `text_docs[0]` and its image as
  `text_docs[1]`. The script builds the `content` object with only the parts that are present.
  ML Commons JSON-escapes `text_docs` before the script runs, so the script must not escape the
  text again.
- **Image format.** The image's MIME type is read from its first bytes (PNG, JPEG, WebP, BMP).
  Anything else fails with `Unsupported image format: send PNG, JPEG, WebP or BMP`.
- **Post-process.** The script returns `embedding.values` from the response as the vector.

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
    "name": "Vertex AI Gemini Embedding 2 model",
    "function_name": "remote",
    "model_group_id": "<MODEL_GROUP_ID>",
    "description": "Vertex AI gemini-embedding-2",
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

Image embedding, with the image passed directly as the `content` parameter. This call bypasses the
pre-process function, so the `mime_type` is given explicitly:

```json
POST /_plugins/_ml/models/<MODEL_ID>/_predict
{
    "parameters": {
        "content": {
            "parts": [
                {
                    "inline_data": {
                        "mime_type": "image/png",
                        "data": "<BASE64_ENCODED_IMAGE>"
                    }
                }
            ]
        }
    }
}
```

Sample response (text call; the image call returns the same shape), trimmed to the first two values:

```json
{
    "inference_results": [
        {
            "output": [
                {
                    "name": "sentence_embedding",
                    "data_type": "FLOAT32",
                    "shape": [
                        1536
                    ],
                    "data": [
                        0.029061403,
                        -0.015142145,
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
PUT /_ingest/pipeline/vertexai-gemini-embedding-2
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

The pipeline maps only `image`. If a document maps both text and image, the model returns one
combined vector for the pair, not an image vector.

### Create an index

The vector dimension is 1536.

```json
PUT /images
{
    "settings": {
        "index.knn": true,
        "default_pipeline": "vertexai-gemini-embedding-2"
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
                "dimension": 1536,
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

`dimension` must equal `output_dimensionality`.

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

### Indexing text

The pipeline above stores only image vectors. To also search a text field, create a second
connector with `"text_prefix": "title: none | text: "`, then register and deploy its model. Add a
second `text_image_embedding` processor to the pipeline that uses that model, with
`field_map` set to `{"text": "<your text field>"}`, and have it write to a separate `knn_vector`
field with the same dimension. Query that field with the first (query-prefix) model.

## Limits

- Text and images only. The model also accepts video, audio and PDF, which this connector does not send.
- Images must be PNG, JPEG, WebP or BMP. The model also accepts HEIC, HEIF and AVIF (for example,
  iPhone photos), but the pre-process function does not recognize them and rejects them. Convert
  these images to one of the supported formats before ingesting them.
- A request is limited to 8,192 input tokens across all parts; an image counts as 258. Longer
  input is truncated without an error.
- Up to 16384 x 16384 pixels per image.

See Google's [multimodal embeddings documentation](https://docs.cloud.google.com/gemini/platform/models/embeddings/get-multimodal-embeddings).

For troubleshooting, see the [Gemini blueprint](./gcp_vertexai_gemini_blueprint.md#troubleshooting).
