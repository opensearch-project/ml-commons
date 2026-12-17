/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Map;

import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.junit.After;
import org.junit.Before;
import org.opensearch.client.Request;
import org.opensearch.client.RequestOptions;
import org.opensearch.client.Response;
import org.opensearch.client.WarningsHandler;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUploadModelChunkIT extends MLCommonsRestTestCase {

    private static final String LOCAL_FILE_SETTING = "plugins.ml_commons.allow_registering_model_via_local_file";

    private static final String REGISTER_MODEL_META = "{\n"
        + "  \"name\": \"upload chunk model\",\n"
        + "  \"function_name\": \"TEXT_EMBEDDING\",\n"
        + "  \"version\": \"1.0.0\",\n"
        + "  \"description\": \"model description from register meta\",\n"
        + "  \"is_enabled\": false,\n"
        + "  \"model_format\": \"TORCH_SCRIPT\",\n"
        + "  \"model_content_size_in_bytes\": 4,\n"
        + "  \"model_content_hash_value\": \"0000000000000000000000000000000000000000000000000000000000000000\",\n"
        + "  \"model_config\": {\n"
        + "    \"model_type\": \"bert\",\n"
        + "    \"embedding_dimension\": 384,\n"
        + "    \"framework_type\": \"sentence_transformers\"\n"
        + "  },\n"
        + "  \"total_chunks\": 1\n"
        + "}";

    @Before
    public void enableLocalFileUpload() throws IOException {
        updateClusterSettings(LOCAL_FILE_SETTING, true);
    }

    @After
    public void disableLocalFileUpload() throws IOException {
        updateClusterSettings(LOCAL_FILE_SETTING, null);
    }

    public void testUploadLastChunkKeepsRegisteredModelFields() throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/models/_register_meta", null, TestHelper.toHttpEntity(REGISTER_MODEL_META), null);
        String modelId = (String) parseResponseToMap(response).get("model_id");
        assertNotNull(modelId);

        Request uploadChunk = new Request("POST", "/_plugins/_ml/models/" + modelId + "/upload_chunk/0");
        uploadChunk.setEntity(new ByteArrayEntity(new byte[] { 1, 2, 3, 4 }, ContentType.APPLICATION_JSON));
        response = client().performRequest(uploadChunk);
        assertEquals("Uploaded", parseResponseToMap(response).get("status"));

        Map<String, Object> stored = getStoredModel(modelId);
        assertEquals("REGISTERED", stored.get("model_state"));
        assertEquals("model description from register meta", stored.get("description"));
        assertEquals(false, stored.get("is_enabled"));
        assertEquals("upload chunk model", stored.get("name"));
        assertEquals(1, ((Number) stored.get("total_chunks")).intValue());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getStoredModel(String modelId) throws IOException {
        Request request = new Request("GET", "/.plugins-ml-model/_doc/" + modelId);
        RequestOptions.Builder options = RequestOptions.DEFAULT.toBuilder();
        options.setWarningsHandler(WarningsHandler.PERMISSIVE);
        request.setOptions(options);
        Map<String, Object> doc = parseResponseToMap(client().performRequest(request));
        return (Map<String, Object>) doc.get("_source");
    }
}
