/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUnknownAccessModeIT extends MLCommonsRestTestCase {

    private static final String CONNECTOR = "{\"name\": \"c\", \"version\": \"1\", \"protocol\": \"http\","
        + " \"credential\": {\"key\": \"dummy\"}, \"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\","
        + " \"url\": \"https://api.openai.com/v1/chat/completions\", \"request_body\": \"{}\"}]}";

    public void testRegisterModelGroupWithUnknownAccessMode_ReturnsBadRequest() throws IOException {
        assertBadRequest("POST", "/_plugins/_ml/model_groups/_register", "{\"name\": \"unknown-access\", \"access_mode\": \"privte\"}");
    }

    public void testUpdateModelGroupWithUnknownAccessMode_ReturnsBadRequest() throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/model_groups/_register", null, "{\"name\": \"unknown-access-update\"}", null);
        String modelGroupId = (String) parseResponseToMap(response).get("model_group_id");

        assertBadRequest("PUT", "/_plugins/_ml/model_groups/" + modelGroupId, "{\"access_mode\": \"privte\"}");
    }

    public void testCreateConnectorWithUnknownAccessMode_ReturnsBadRequest() throws IOException {
        assertBadRequest(
            "POST",
            "/_plugins/_ml/connectors/_create",
            "{\"name\": \"c\", \"version\": \"1\", \"protocol\": \"http\", \"access_mode\": \"privte\","
                + " \"credential\": {\"key\": \"dummy\"}, \"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\","
                + " \"url\": \"https://api.openai.com/v1/chat/completions\", \"request_body\": \"{}\"}]}"
        );
    }

    public void testRegisterModelWithUnknownAccessMode_ReturnsBadRequest() throws IOException {
        assertBadRequest(
            "POST",
            "/_plugins/_ml/models/_register",
            "{\"name\": \"unknown-access-model\", \"function_name\": \"remote\", \"connector_id\": \"any\", \"access_mode\": \"privte\"}"
        );
    }

    public void testUpdateConnectorWithUnknownAccessMode_ReturnsBadRequest() throws IOException {
        Response response = TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/connectors/_create", null, CONNECTOR, null);
        String connectorId = (String) parseResponseToMap(response).get("connector_id");

        assertBadRequest("PUT", "/_plugins/_ml/connectors/" + connectorId, "{\"access_mode\": \"privte\"}");
    }

    private void assertBadRequest(String method, String path, String body) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, path, null, body, null));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("Wrong access value"));
    }

}
