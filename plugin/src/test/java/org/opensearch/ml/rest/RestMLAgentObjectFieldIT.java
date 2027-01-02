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

/**
 * A non-object value for an agent's map fields gets a 400 instead of being dropped (#5460).
 */
public class RestMLAgentObjectFieldIT extends MLCommonsRestTestCase {

    private static final String REGISTER = "/_plugins/_ml/agents/_register";

    public void testNonObjectFieldsAreBadRequest() throws IOException {
        assertBadRequest("POST", REGISTER, "{\"name\": \"a\", \"type\": \"flow\", \"parameters\": \"abc\"}");
        assertBadRequest(
            "POST",
            REGISTER,
            "{\"name\": \"a\", \"type\": \"flow\", \"tools\": [{\"type\": \"ListIndexTool\", \"parameters\": \"abc\"}]}"
        );
        assertBadRequest(
            "POST",
            REGISTER,
            "{\"name\": \"a\", \"type\": \"flow\", \"tools\": [{\"type\": \"ListIndexTool\", \"config\": [\"abc\"]}]}"
        );

        String agentId = register("{\"name\": \"a\", \"type\": \"flow\", \"parameters\": {\"k\": \"v\"}}");
        assertBadRequest("PUT", "/_plugins/_ml/agents/" + agentId, "{\"parameters\": \"abc\"}");

        Map<String, Object> agent = parseResponseToMap(
            TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/agents/" + agentId, null, "", null)
        );
        assertEquals(Map.of("k", "v"), agent.get("parameters"));
    }

    public void testObjectAndNullFieldsAreAccepted() throws IOException {
        String agentId = register(
            "{\"name\": \"a\", \"type\": \"flow\", \"parameters\": null, \"tools\": [{\"type\": \"ListIndexTool\", \"parameters\": {\"p\": \"q\"}}]}"
        );
        Map<String, Object> agent = parseResponseToMap(
            TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/agents/" + agentId, null, "", null)
        );
        assertEquals(Map.of("p", "q"), ((Map<?, ?>) ((List<?>) agent.get("tools")).get(0)).get("parameters"));
    }

    private String register(String body) throws IOException {
        Response response = TestHelper.makeRequest(client(), "POST", REGISTER, null, body, null);
        return (String) parseResponseToMap(response).get("agent_id");
    }

    private void assertBadRequest(String method, String uri, String body) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(body, 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("expecting token of type [START_OBJECT]"));
    }
}
