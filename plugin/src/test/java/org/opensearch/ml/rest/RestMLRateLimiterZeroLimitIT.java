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

public class RestMLRateLimiterZeroLimitIT extends MLCommonsRestTestCase {

    private static final String CONNECTOR = "{\n"
        + "  \"name\": \"Zero rate limit connector\",\n"
        + "  \"description\": \"Connector for the zero rate limit test\",\n"
        + "  \"version\": 1,\n"
        + "  \"protocol\": \"http\",\n"
        + "  \"parameters\": { \"endpoint\": \"api.openai.com\" },\n"
        + "  \"credential\": { \"openAI_key\": \"dummy\" },\n"
        + "  \"actions\": [\n"
        + "    {\n"
        + "      \"action_type\": \"predict\",\n"
        + "      \"method\": \"POST\",\n"
        + "      \"url\": \"https://${parameters.endpoint}/v1/chat/completions\",\n"
        + "      \"headers\": { \"Authorization\": \"Bearer ${credential.openAI_key}\" },\n"
        + "      \"request_body\": \"{}\"\n"
        + "    }\n"
        + "  ]\n"
        + "}";

    private static final String ZERO_LIMIT = "{\"limit\": \"0\", \"unit\": \"SECONDS\"}";

    @Before
    public void setup() throws Exception {
        RestMLRemoteInferenceIT.disableClusterConnectorAccessControl();
    }

    public void testRegisterModelWithZeroLimit_IsRejected() throws IOException {
        String connectorId = (String) parseResponseToMap(RestMLRemoteInferenceIT.createConnector(CONNECTOR)).get("connector_id");
        String body = "{\"name\": \"zero-limit\", \"function_name\": \"remote\", \"connector_id\": \""
            + connectorId
            + "\", \"rate_limiter\": "
            + ZERO_LIMIT
            + "}";

        assertBadRequest("POST", "/_plugins/_ml/models/_register?deploy=true", body);
    }

    public void testUpdateModelWithZeroLimit_IsRejected() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "zero-limit-update", false);

        assertBadRequest("PUT", "/_plugins/_ml/models/" + modelId, "{\"rate_limiter\": " + ZERO_LIMIT + "}");
    }

    public void testCreateAndUpdateControllerWithZeroLimit_IsRejected() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "zero-limit-controller", true);
        String body = "{\"user_rate_limiter\": {\"alice\": " + ZERO_LIMIT + "}}";

        assertBadRequest("POST", "/_plugins/_ml/controllers/" + modelId, body);

        TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/controllers/" + modelId,
                null,
                "{\"user_rate_limiter\": {\"alice\": {\"limit\": \"1\", \"unit\": \"SECONDS\"}}}",
                null
            );
        assertBadRequest("PUT", "/_plugins/_ml/controllers/" + modelId, body);

        Response controller = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/controllers/" + modelId, null, "", null);
        Map<String, Object> alice = (Map<String, Object>) ((Map<String, Object>) parseResponseToMap(controller).get("user_rate_limiter"))
            .get("alice");
        assertEquals("1", alice.get("limit"));
    }

    public void testUpdateModelWithUnitOnly_StoredZeroLimit_IsRejected() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "zero-limit-legacy-model", false);
        // A model saved with a zero limit before limits were checked. The admin client can write the system index even with
        // system index protection on.
        TestHelper
            .makeRequest(
                adminClient(),
                "POST",
                "/.plugins-ml-model/_update/" + modelId + "?refresh=true",
                null,
                "{\"doc\": {\"rate_limiter\": {\"limit\": \"0\"}}}",
                null
            );

        assertBadRequest("PUT", "/_plugins/_ml/models/" + modelId, "{\"rate_limiter\": {\"unit\": \"SECONDS\"}}");

        Map<String, Object> rateLimiter = (Map<String, Object>) storedSource("/.plugins-ml-model/_doc/" + modelId).get("rate_limiter");
        assertEquals(Map.of("limit", "0"), rateLimiter);
        // An update that doesn't touch the rate limiter isn't blocked by it.
        TestHelper.makeRequest(client(), "PUT", "/_plugins/_ml/models/" + modelId, null, "{\"description\": \"updated\"}", null);
    }

    public void testUpdateControllerWithUnitOnly_StoredZeroLimit_IsRejected() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "zero-limit-legacy-controller", false);
        TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/controllers/" + modelId,
                null,
                "{\"user_rate_limiter\": {\"alice\": {\"limit\": \"1\", \"unit\": \"SECONDS\"}}}",
                null
            );
        // A user saved with a zero limit before limits were checked.
        TestHelper
            .makeRequest(
                adminClient(),
                "PUT",
                "/.plugins-ml-controller/_doc/" + modelId + "?refresh=true",
                null,
                "{\"model_id\": \""
                    + modelId
                    + "\", \"user_rate_limiter\": {\"alice\": {\"limit\": \"1\", \"unit\": \"SECONDS\"}, \"bob\": {\"limit\": \"0\"}}}",
                null
            );

        assertBadRequest("PUT", "/_plugins/_ml/controllers/" + modelId, "{\"user_rate_limiter\": {\"bob\": {\"unit\": \"SECONDS\"}}}");

        Map<String, Object> users = (Map<String, Object>) storedSource("/.plugins-ml-controller/_doc/" + modelId).get("user_rate_limiter");
        assertEquals(Map.of("limit", "0"), users.get("bob"));
        // Updating another user isn't blocked by the stored one.
        TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_plugins/_ml/controllers/" + modelId,
                null,
                "{\"user_rate_limiter\": {\"alice\": {\"limit\": \"2\"}}}",
                null
            );
    }

    private Map<String, Object> storedSource(String path) throws IOException {
        Response response = TestHelper.makeRequest(adminClient(), "GET", path, null, "", null);
        return (Map<String, Object>) parseResponseToMap(response).get("_source");
    }

    private void assertBadRequest(String method, String path, String body) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, path, null, body, null));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("Limit field must be a positive number."));
    }
}
