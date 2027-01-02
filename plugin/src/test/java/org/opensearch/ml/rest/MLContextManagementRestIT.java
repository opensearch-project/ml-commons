/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class MLContextManagementRestIT extends MLCommonsRestTestCase {

    @Before
    public void setup() throws IOException {
        // Enable agent framework
        updateClusterSettings("plugins.ml_commons.agent_framework_enabled", true);
    }

    @Test
    public void testCreateAndUpdateContextManagementTemplate() throws IOException {
        String templateName = "test_template_" + System.currentTimeMillis();

        // Test create with POST
        String createRequestBody = "{\n"
            + "  \"name\": \""
            + templateName
            + "\",\n"
            + "  \"description\": \"Test template for integration test\",\n"
            + "  \"hooks\": {\n"
            + "    \"pre_execution\": [\n"
            + "      {\n"
            + "        \"type\": \"SlidingWindowManager\"\n"
            + "      }\n"
            + "    ]\n"
            + "  }\n"
            + "}";

        Response createResponse = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/context_management/" + templateName,
                null,
                TestHelper.toHttpEntity(createRequestBody),
                null
            );
        assertEquals(200, createResponse.getStatusLine().getStatusCode());

        // Test update with PUT
        String updateRequestBody = "{\n"
            + "  \"name\": \""
            + templateName
            + "\",\n"
            + "  \"description\": \"Updated test template\",\n"
            + "  \"hooks\": {\n"
            + "    \"pre_execution\": [\n"
            + "      {\n"
            + "        \"type\": \"SlidingWindowManager\"\n"
            + "      }\n"
            + "    ]\n"
            + "  }\n"
            + "}";

        Response updateResponse = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_plugins/_ml/context_management/" + templateName,
                null,
                TestHelper.toHttpEntity(updateRequestBody),
                null
            );
        assertEquals(200, updateResponse.getStatusLine().getStatusCode());

        // Verify the template was updated
        Response getResponse = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/context_management/" + templateName, null, "", null);
        assertEquals(200, getResponse.getStatusLine().getStatusCode());

        Map<String, Object> responseMap = parseResponseToMap(getResponse);
        assertEquals("Updated test template", responseMap.get("description"));

        // Clean up
        TestHelper.makeRequest(client(), "DELETE", "/_plugins/_ml/context_management/" + templateName, null, "", null);
    }

    private static final String PATH = "/_plugins/_ml/context_management/";

    private static String body(String description, String typeJson) {
        return "{\"description\": \"" + description + "\", \"hooks\": {\"PRE_LLM\": [{\"type\": " + typeJson + "}]}}";
    }

    private void assertBadRequest(String method, String templateName, String requestBody, String expectedReason) {
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> TestHelper.makeRequest(client(), method, PATH + templateName, null, TestHelper.toHttpEntity(requestBody), null)
        );
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(expectedReason));
    }

    @Test
    public void testCreateAndUpdateRejectInvalidInput() throws IOException {
        String templateName = "invalid_input_" + System.currentTimeMillis();
        String longDescription = "a".repeat(1001);
        String tooLong = "must be at most 1000 characters";
        String unsupportedType = "Invalid context manager type";
        String notString = "expecting token of type [VALUE_STRING]";

        // Create
        assertBadRequest("POST", templateName, body(longDescription, "\"SlidingWindowManager\""), tooLong);
        assertBadRequest("POST", templateName, body("ok", "\"Bogus\""), unsupportedType);
        assertBadRequest("POST", templateName, body("ok", "5000"), notString);

        // Update an existing template
        Response createResponse = TestHelper
            .makeRequest(
                client(),
                "POST",
                PATH + templateName,
                null,
                TestHelper.toHttpEntity(body("ok", "\"SlidingWindowManager\"")),
                null
            );
        assertEquals(200, createResponse.getStatusLine().getStatusCode());
        try {
            assertBadRequest("PUT", templateName, body(longDescription, "\"SlidingWindowManager\""), tooLong);
            assertBadRequest("PUT", templateName, body("ok", "\"Bogus\""), unsupportedType);
            assertBadRequest("PUT", templateName, body("ok", "5000"), notString);

            // Rejected updates leave the stored template unchanged
            Response getResponse = TestHelper.makeRequest(client(), "GET", PATH + templateName, null, "", null);
            assertEquals("ok", parseResponseToMap(getResponse).get("description"));
        } finally {
            TestHelper.makeRequest(client(), "DELETE", PATH + templateName, null, "", null);
        }
    }
}
