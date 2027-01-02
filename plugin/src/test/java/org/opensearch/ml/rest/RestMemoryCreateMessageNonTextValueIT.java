/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMemoryCreateMessageNonTextValueIT extends MLCommonsRestTestCase {

    public void testCreateMessageWithNonTextValue_ReturnsBadRequest() throws IOException {
        String messagesPath = "/_plugins/_ml/memory/" + createMemory() + "/messages";

        assertBadRequest(messagesPath, "{\"input\": {\"text\": \"question\"}}", "input must be a string");
        assertBadRequest(messagesPath, "{\"input\": \"question\", \"response\": [\"answer\"]}", "response must be a string");

        Map<String, Object> messages = parseResponseToMap(TestHelper.makeRequest(client(), "GET", messagesPath, null, "", null));
        assertTrue(((List<?>) messages.get("messages")).isEmpty());
    }

    public void testCreateMessageWithNullValue_TreatsItAsOmitted() throws IOException {
        String messagesPath = "/_plugins/_ml/memory/" + createMemory() + "/messages";

        Response response = TestHelper
            .makeRequest(client(), "POST", messagesPath, null, "{\"input\": null, \"response\": \"answer\"}", null);
        String messageId = (String) parseResponseToMap(response).get("message_id");

        Map<String, Object> message = parseResponseToMap(
            TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/memory/message/" + messageId, null, "", null)
        );
        assertEquals("answer", message.get("response"));
        assertFalse(message.containsKey("input"));
    }

    private String createMemory() throws IOException {
        Response response = TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/memory", null, "{\"name\": \"memory\"}", null);
        return (String) parseResponseToMap(response).get("memory_id");
    }

    private void assertBadRequest(String path, String body, String message) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), "POST", path, null, body, null));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
