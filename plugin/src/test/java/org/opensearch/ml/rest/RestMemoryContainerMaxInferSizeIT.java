/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Map;

import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * A memory container rejects a negative max_infer_size, and an update can change max_infer_size without repeating llm_id.
 */
public class RestMemoryContainerMaxInferSizeIT extends MLCommonsRestTestCase {

    private static final String CREATE_PATH = "/_plugins/_ml/memory_containers/_create";
    private static final String CONTAINER_PATH = "/_plugins/_ml/memory_containers/";

    private static final String CONNECTOR = "{\"name\": \"max infer size connector\", \"version\": 1, \"protocol\": \"http\","
        + " \"parameters\": {\"model\": \"gpt-4o\"}, \"credential\": {\"openAI_key\": \"key\"},"
        + " \"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\","
        + " \"url\": \"https://api.openai.com/v1/chat/completions\", \"request_body\": \"{}\"}]}";

    private String llmId;

    @Before
    public void setup() throws IOException, InterruptedException {
        updateClusterSettings("plugins.ml_commons.agentic_memory_enabled", true);
        llmId = registerRemoteModel(CONNECTOR, "max-infer-size-llm", false);
    }

    public void testNegativeMaxInferSizeIsRejected() throws IOException {
        String body = "{\"name\": \"negative\", \"configuration\": {\"llm_id\": \"" + llmId + "\", \"max_infer_size\": -1}}";
        ResponseException e = assertThrows(ResponseException.class, () -> request("POST", CREATE_PATH, body));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("Maximum infer size cannot be negative"));
    }

    public void testUpdateMaxInferSizeWithoutLlmId() throws IOException {
        String body = "{\"name\": \"update\", \"configuration\": {\"llm_id\": \"" + llmId + "\", \"max_infer_size\": 5}}";
        String containerId = (String) parseResponseToMap(request("POST", CREATE_PATH, body)).get("memory_container_id");

        request("PUT", CONTAINER_PATH + containerId, "{\"configuration\": {\"max_infer_size\": 3}}");

        Map<String, Object> container = parseResponseToMap(request("GET", CONTAINER_PATH + containerId, null));
        Map<?, ?> configuration = (Map<?, ?>) container.get("configuration");
        assertEquals(llmId, configuration.get("llm_id"));
        assertEquals(3, ((Number) configuration.get("max_infer_size")).intValue());
    }

    private Response request(String method, String uri, String body) throws IOException {
        return TestHelper.makeRequest(client(), method, uri, null, body, null);
    }
}
