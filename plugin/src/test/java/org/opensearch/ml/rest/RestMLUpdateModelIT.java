/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

import org.opensearch.client.Request;
import org.opensearch.client.RequestOptions;
import org.opensearch.client.Response;
import org.opensearch.client.WarningsHandler;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUpdateModelIT extends MLCommonsRestTestCase {

    private static final String REGISTER_MODEL_WITH_CONNECTOR = "{\n"
        + "  \"name\": \"update credential model\",\n"
        + "  \"function_name\": \"remote\",\n"
        + "  \"connector\": {\n"
        + "    \"name\": \"internal connector\",\n"
        + "    \"version\": 1,\n"
        + "    \"protocol\": \"aws_sigv4\",\n"
        + "    \"parameters\": { \"region\": \"us-east-1\", \"service_name\": \"bedrock\" },\n"
        + "    \"credential\": { \"access_key\": \"old-access\", \"secret_key\": \"old-secret\", \"session_token\": \"old-token\" },\n"
        + "    \"actions\": [\n"
        + "      {\n"
        + "        \"action_type\": \"predict\",\n"
        + "        \"method\": \"POST\",\n"
        + "        \"url\": \"https://bedrock-runtime.us-east-1.amazonaws.com/model/test-model/invoke\",\n"
        + "        \"headers\": { \"content-type\": \"application/json\" },\n"
        + "        \"request_body\": \"{ \\\"inputText\\\": \\\"${parameters.inputText}\\\" }\"\n"
        + "      }\n"
        + "    ]\n"
        + "  }\n"
        + "}";

    @SuppressWarnings("unchecked")
    public void testUpdateConnectorCredentialReplacesStoredCredential() throws IOException {
        Response response = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/models/_register",
                null,
                TestHelper.toHttpEntity(REGISTER_MODEL_WITH_CONNECTOR),
                null
            );
        String modelId = (String) parseResponseToMap(response).get("model_id");
        assertNotNull(modelId);

        try {
            // Switch from temporary credentials to long-term keys, which have no session token.
            String updateBody = "{ \"connector\": { \"credential\": { \"access_key\": \"new-access\", \"secret_key\": \"new-secret\" } } }";
            response = TestHelper
                .makeRequest(client(), "PUT", "/_plugins/_ml/models/" + modelId, null, TestHelper.toHttpEntity(updateBody), null);
            assertEquals(200, response.getStatusLine().getStatusCode());

            Map<String, Object> connector = (Map<String, Object>) getStoredModel(modelId).get("connector");
            Map<String, Object> credential = (Map<String, Object>) connector.get("credential");
            assertEquals(Set.of("access_key", "secret_key"), credential.keySet());
            assertEquals("internal connector", connector.get("name"));
            assertEquals("update credential model", getStoredModel(modelId).get("name"));

            // The rewritten model still loads through the API.
            response = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/models/" + modelId, null, "", null);
            assertEquals(200, response.getStatusLine().getStatusCode());
        } finally {
            TestHelper.makeRequest(client(), "DELETE", "/_plugins/_ml/models/" + modelId, null, "", null);
        }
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
