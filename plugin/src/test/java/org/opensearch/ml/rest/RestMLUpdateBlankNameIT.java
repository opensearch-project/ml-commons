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

public class RestMLUpdateBlankNameIT extends MLCommonsRestTestCase {

    private static final String CONNECTOR = "{\"name\": \"blank-name-it\", \"version\": 1, \"protocol\": \"http\","
        + " \"parameters\": {\"endpoint\": \"api.openai.com\"}, \"credential\": {\"openAI_key\": \"dummy\"},"
        + " \"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\","
        + " \"url\": \"https://api.openai.com/v1/chat/completions\", \"request_body\": \"{}\"}]}";

    public void testUpdateWithBlankName_ReturnsBadRequest() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "blank-name-it-model", false);
        String modelPath = "/_plugins/_ml/models/" + modelId;
        Map<String, Object> model = getResource(modelPath);
        String connectorPath = "/_plugins/_ml/connectors/" + model.get("connector_id");
        String groupPath = "/_plugins/_ml/model_groups/" + model.get("model_group_id");

        assertBlankNameRejected(modelPath, "Model Name cannot be blank", "blank-name-it-model");
        assertBlankNameRejected(connectorPath, "Model connector name cannot be blank", "blank-name-it");
        String groupName = (String) getResource(groupPath).get("name");
        assertBlankNameRejected(groupPath, "Model group name cannot be blank", groupName);

        // An update without a name keeps working.
        TestHelper.makeRequest(client(), "PUT", modelPath, null, "{\"description\": \"updated\"}", null);
        assertEquals("updated", getResource(modelPath).get("description"));
    }

    private void assertBlankNameRejected(String path, String message, String expectedName) throws IOException {
        for (String name : new String[] { "", "   " }) {
            ResponseException e = expectThrows(
                ResponseException.class,
                () -> TestHelper.makeRequest(client(), "PUT", path, null, "{\"name\": \"" + name + "\"}", null)
            );
            assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
            assertTrue(e.getMessage(), e.getMessage().contains(message));
        }
        assertEquals(expectedName, getResource(path).get("name"));
    }

    private Map<String, Object> getResource(String path) throws IOException {
        Response response = TestHelper.makeRequest(client(), "GET", path, null, "", null);
        return parseResponseToMap(response);
    }
}
