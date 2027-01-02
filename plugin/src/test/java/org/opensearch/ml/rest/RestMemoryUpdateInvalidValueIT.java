/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Map;

import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMemoryUpdateInvalidValueIT extends MLCommonsRestTestCase {

    public void testUpdateMemoryWithInvalidValue_ReturnsBadRequest() throws IOException {
        String memoryId = (String) request("POST", "/_plugins/_ml/memory", "{\"name\": \"memory\", \"additional_info\": {\"k\": \"v\"}}")
            .get("memory_id");

        assertBadRequest("PUT", "/_plugins/_ml/memory/" + memoryId, "{\"name\": null}", "name can't be null");
        assertBadRequest("PUT", "/_plugins/_ml/memory/" + memoryId, "{\"additional_info\": null}", "additional_info can't be null");
        assertBadRequest("PUT", "/_plugins/_ml/memory/" + memoryId, "{\"name\": 5}", "name must be a string");

        Map<String, Object> memory = request("GET", "/_plugins/_ml/memory/" + memoryId, "");
        assertEquals("memory", memory.get("name"));
        assertEquals(Map.of("k", "v"), memory.get("additional_info"));
        // A rejected update leaves every memory readable, so listing them still works.
        request("GET", "/_plugins/_ml/memory", "");
    }

    public void testUpdateMessageWithInvalidValue_ReturnsBadRequest() throws IOException {
        String memoryId = (String) request("POST", "/_plugins/_ml/memory", "{\"name\": \"memory\"}").get("memory_id");
        String messageId = (String) request(
            "POST",
            "/_plugins/_ml/memory/" + memoryId + "/messages",
            "{\"input\": \"question\", \"response\": \"answer\", \"additional_info\": {\"k\": \"v\"}}"
        ).get("message_id");

        String path = "/_plugins/_ml/memory/message/" + messageId;
        assertBadRequest("PUT", path, "{\"response\": null}", "response can't be null");
        assertBadRequest("PUT", path, "{\"additional_info\": null}", "additional_info can't be null");
        assertBadRequest("PUT", path, "{\"response\": 5}", "response must be a string");
        assertBadRequest("PUT", path, "{\"additional_info\": \"text\"}", "additional_info must be an object");

        Map<String, Object> message = request("GET", "/_plugins/_ml/memory/message/" + messageId, "");
        assertEquals("answer", message.get("response"));
        assertEquals(Map.of("k", "v"), message.get("additional_info"));
        request("GET", "/_plugins/_ml/memory/" + memoryId + "/messages", "");
    }

    private Map<String, Object> request(String method, String path, String body) throws IOException {
        Response response = TestHelper.makeRequest(client(), method, path, null, body, null);
        return parseResponseToMap(response);
    }

    private void assertBadRequest(String method, String path, String body, String message) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, path, null, body, null));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
