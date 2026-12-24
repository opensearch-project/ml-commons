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

public class RestMLControllerMalformedRateLimiterIT extends MLCommonsRestTestCase {

    private static final String CONNECTOR = "{\"name\": \"controller-it\", \"version\": 1, \"protocol\": \"http\","
        + " \"parameters\": {\"endpoint\": \"api.openai.com\"}, \"credential\": {\"openAI_key\": \"dummy\"},"
        + " \"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\","
        + " \"url\": \"https://api.openai.com/v1/chat/completions\", \"request_body\": \"{}\"}]}";

    private String controllerPath;

    @Before
    public void registerModel() throws IOException, InterruptedException {
        controllerPath = "/_plugins/_ml/controllers/" + registerRemoteModel(CONNECTOR, "controller-it-model", false);
    }

    public void testMalformedUserRateLimiter_ReturnsBadRequest() throws IOException {
        for (String method : new String[] { "POST", "PUT" }) {
            assertBadRequest(method, "{\"user_rate_limiter\": {\"alice\": \"abc\"}}", "Invalid rate limiter for user alice");
            assertBadRequest(method, "{\"user_rate_limiter\": [1]}", "expecting token of type [START_OBJECT] but found [START_ARRAY]");
            assertBadRequest(method, "{\"user_rate_limiter\": \"alice\"}", "expecting token of type [START_OBJECT]");
            if (method.equals("POST")) {
                Response response = TestHelper
                    .makeRequest(
                        client(),
                        method,
                        controllerPath,
                        null,
                        "{\"user_rate_limiter\": {\"alice\": {\"limit\": \"2\", \"unit\": \"MINUTES\"}}}",
                        null
                    );
                assertEquals("CREATED", parseResponseToMap(response).get("status"));
            }
        }
        Map<String, Object> controller = parseResponseToMap(TestHelper.makeRequest(client(), "GET", controllerPath, null, "", null));
        assertEquals(Map.of("alice", Map.of("limit", "2", "unit", "MINUTES")), controller.get("user_rate_limiter"));
    }

    private void assertBadRequest(String method, String body, String message) {
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> TestHelper.makeRequest(client(), method, controllerPath, null, body, null)
        );
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
