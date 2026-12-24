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
import org.opensearch.client.ResponseException;
import org.opensearch.client.WarningsHandler;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUploadModelChunkValidationIT extends MLCommonsRestTestCase {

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

    public void testUploadChunkNumberOutOfRangeReturnsBadRequest() throws IOException {
        String modelId = registerModelMeta();
        Map<String, String> expectedErrors = Map.of("1", "Chunk number exceeds total chunks", "-1", "Chunk number must not be negative");
        for (Map.Entry<String, String> expected : expectedErrors.entrySet()) {
            ResponseException e = expectThrows(
                ResponseException.class,
                () -> uploadChunk(modelId, expected.getKey(), new byte[] { 1, 2, 3, 4 })
            );
            assertEquals("chunk " + expected.getKey(), 400, e.getResponse().getStatusLine().getStatusCode());
            assertTrue(TestHelper.httpEntityToString(e.getResponse().getEntity()).contains(expected.getValue()));
        }
        // Nothing was stored for the rejected chunks.
        assertEquals(404, getChunkStatus(modelId + "_-1"));
        assertEquals(404, getChunkStatus(modelId + "_1"));
    }

    public void testUploadEmptyChunkReturnsBadRequest() throws IOException {
        String modelId = registerModelMeta();
        ResponseException e = expectThrows(ResponseException.class, () -> uploadChunk(modelId, "0", new byte[0]));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
    }

    private String registerModelMeta() throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/models/_register_meta", null, TestHelper.toHttpEntity(REGISTER_MODEL_META), null);
        String modelId = (String) parseResponseToMap(response).get("model_id");
        assertNotNull(modelId);
        return modelId;
    }

    private Response uploadChunk(String modelId, String chunkNumber, byte[] content) throws IOException {
        Request uploadChunk = new Request("POST", "/_plugins/_ml/models/" + modelId + "/upload_chunk/" + chunkNumber);
        uploadChunk.setEntity(new ByteArrayEntity(content, ContentType.APPLICATION_JSON));
        return client().performRequest(uploadChunk);
    }

    private int getChunkStatus(String chunkId) throws IOException {
        Request request = new Request("GET", "/.plugins-ml-model/_doc/" + chunkId);
        RequestOptions.Builder options = RequestOptions.DEFAULT.toBuilder();
        options.setWarningsHandler(WarningsHandler.PERMISSIVE);
        request.setOptions(options);
        try {
            return client().performRequest(request).getStatusLine().getStatusCode();
        } catch (ResponseException e) {
            return e.getResponse().getStatusLine().getStatusCode();
        }
    }
}
