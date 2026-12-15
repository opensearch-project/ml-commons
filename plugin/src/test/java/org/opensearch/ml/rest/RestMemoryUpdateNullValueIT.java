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

public class RestMemoryUpdateNullValueIT extends MLCommonsRestTestCase {

    public void testUpdateMemoryWithNullValue_ReturnsBadRequest() throws IOException {
        String memoryId = (String) request("POST", "/_plugins/_ml/memory", "{\"name\": \"memory\", \"additional_info\": {\"k\": \"v\"}}")
            .get("memory_id");

        assertBadRequest("PUT", "/_plugins/_ml/memory/" + memoryId, "name");
        assertBadRequest("PUT", "/_plugins/_ml/memory/" + memoryId, "additional_info");

        Map<String, Object> memory = request("GET", "/_plugins/_ml/memory/" + memoryId, "");
        assertEquals("memory", memory.get("name"));
        assertEquals(Map.of("k", "v"), memory.get("additional_info"));
    }

    public void testUpdateMessageWithNullValue_ReturnsBadRequest() throws IOException {
        String memoryId = (String) request("POST", "/_plugins/_ml/memory", "{\"name\": \"memory\"}").get("memory_id");
        String messageId = (String) request(
            "POST",
            "/_plugins/_ml/memory/" + memoryId + "/messages",
            "{\"input\": \"question\", \"response\": \"answer\", \"additional_info\": {\"k\": \"v\"}}"
        ).get("message_id");

        assertBadRequest("PUT", "/_plugins/_ml/memory/message/" + messageId, "response");
        assertBadRequest("PUT", "/_plugins/_ml/memory/message/" + messageId, "additional_info");

        Map<String, Object> message = request("GET", "/_plugins/_ml/memory/message/" + messageId, "");
        assertEquals("answer", message.get("response"));
        assertEquals(Map.of("k", "v"), message.get("additional_info"));
    }

    private Map<String, Object> request(String method, String path, String body) throws IOException {
        Response response = TestHelper.makeRequest(client(), method, path, null, body, null);
        return parseResponseToMap(response);
    }

    private void assertBadRequest(String method, String path, String field) {
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> TestHelper.makeRequest(client(), method, path, null, "{\"" + field + "\": null}", null)
        );
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(field + " can't be null"));
    }
}
