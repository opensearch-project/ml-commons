/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMLMalformedInputIT extends MLCommonsRestTestCase {

    private static final String CONNECTOR = "{\n"
        + "  \"name\": \"Malformed input connector\",\n"
        + "  \"description\": \"Connector for the malformed input test\",\n"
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

    @Before
    public void setup() throws Exception {
        RestMLRemoteInferenceIT.disableClusterConnectorAccessControl();
    }

    public void testPredictWithArrayParameters_ReturnsBadRequest() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "malformed-input", true);

        assertBadRequest("/_plugins/_ml/models/" + modelId + "/_predict", "{\"parameters\": [1]}", "parameters must be an object");
        assertBadRequest(
            "/_plugins/_ml/models/" + modelId + "/_predict",
            "{\"parameters\": {\"n\": " + "9".repeat(1001) + "}}",
            "Number value length (1001) exceeds the maximum allowed (1000"
        );
    }

    public void testExecuteAgentWithMalformedInput_ReturnsBadRequest() throws IOException {
        Response response = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/agents/_register",
                null,
                "{\"name\": \"malformed-input\", \"type\": \"flow\", \"tools\": [{\"type\": \"ListIndexTool\"}]}",
                null
            );
        String executePath = "/_plugins/_ml/agents/" + parseResponseToMap(response).get("agent_id") + "/_execute";

        assertBadRequest(executePath, "{\"parameters\": [1]}", "parameters must be an object");
        assertBadRequest(executePath, "{\"input\": [1]}", "expecting token of type [START_OBJECT]");
    }

    private void assertBadRequest(String path, String body, String message) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), "POST", path, null, body, null));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
