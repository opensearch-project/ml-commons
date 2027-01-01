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

public class RestMLUpdateConnectorIT extends MLCommonsRestTestCase {

    private static final String AWS_CONNECTOR = "{\n"
        + "  \"name\": \"update credential connector\",\n"
        + "  \"version\": 1,\n"
        + "  \"protocol\": \"aws_sigv4\",\n"
        + "  \"parameters\": { \"region\": \"us-east-1\", \"service_name\": \"bedrock\" },\n"
        + "  \"credential\": { \"access_key\": \"old-access\", \"secret_key\": \"old-secret\", \"session_token\": \"old-token\" },\n"
        + "  \"actions\": [\n"
        + "    {\n"
        + "      \"action_type\": \"predict\",\n"
        + "      \"method\": \"POST\",\n"
        + "      \"url\": \"https://bedrock-runtime.us-east-1.amazonaws.com/model/test-model/invoke\",\n"
        + "      \"headers\": { \"content-type\": \"application/json\" },\n"
        + "      \"request_body\": \"{ \\\"inputText\\\": \\\"${parameters.inputText}\\\" }\"\n"
        + "    }\n"
        + "  ]\n"
        + "}";

    @SuppressWarnings("unchecked")
    public void testUpdateCredentialReplacesStoredCredential() throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/connectors/_create", null, TestHelper.toHttpEntity(AWS_CONNECTOR), null);
        String connectorId = (String) parseResponseToMap(response).get("connector_id");
        assertNotNull(connectorId);

        try {
            // Switch from temporary credentials to long-term keys, which have no session token.
            String updateBody = "{ \"credential\": { \"access_key\": \"new-access\", \"secret_key\": \"new-secret\" } }";
            response = TestHelper
                .makeRequest(client(), "PUT", "/_plugins/_ml/connectors/" + connectorId, null, TestHelper.toHttpEntity(updateBody), null);
            assertEquals(200, response.getStatusLine().getStatusCode());

            Map<String, Object> stored = getStoredConnector(connectorId);
            Map<String, Object> credential = (Map<String, Object>) stored.get("credential");
            assertEquals(Set.of("access_key", "secret_key"), credential.keySet());
            assertEquals("update credential connector", stored.get("name"));
        } finally {
            TestHelper.makeRequest(client(), "DELETE", "/_plugins/_ml/connectors/" + connectorId, null, "", null);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> getStoredConnector(String connectorId) throws IOException {
        Request request = new Request("GET", "/.plugins-ml-connector/_doc/" + connectorId);
        RequestOptions.Builder options = RequestOptions.DEFAULT.toBuilder();
        options.setWarningsHandler(WarningsHandler.PERMISSIVE);
        request.setOptions(options);
        Map<String, Object> doc = parseResponseToMap(adminClient().performRequest(request));
        return (Map<String, Object>) doc.get("_source");
    }
}
