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

public class RestMLMemoryObjectFieldIT extends MLCommonsRestTestCase {

    private static final String CONTAINERS = "/_plugins/_ml/memory_containers";
    private static final String MESSAGES = "\"messages\": [{\"role\": \"user\", \"content\": [{\"type\": \"text\", \"text\": \"hi\"}]}]";

    private String containerId;

    @Before
    public void createContainer() throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", CONTAINERS + "/_create", null, "{\"name\": \"object-field-container\"}", null);
        containerId = (String) parseResponseToMap(response).get("memory_container_id");
    }

    public void testAddMemoriesWithNonObjectNamespace_ReturnsBadRequest() throws IOException {
        String path = CONTAINERS + "/" + containerId + "/memories";
        assertBadRequest(path, "{" + MESSAGES + ", \"namespace\": \"user-1\", \"infer\": false}");
        assertBadRequest(path, "{" + MESSAGES + ", \"namespace\": [\"user-1\"], \"infer\": false}");
        assertBadRequest(path, "{" + MESSAGES + ", \"tags\": \"x\", \"infer\": false}");

        Response response = TestHelper
            .makeRequest(
                client(),
                "POST",
                path,
                null,
                "{" + MESSAGES + ", \"namespace\": {\"user_id\": \"user-1\"}, \"infer\": false}",
                null
            );
        String workingMemoryId = (String) parseResponseToMap(response).get("working_memory_id");
        Map<String, Object> stored = parseResponseToMap(
            TestHelper.makeRequest(client(), "GET", path + "/working/" + workingMemoryId, null, "", null)
        );
        assertEquals(Map.of("user_id", "user-1"), stored.get("namespace"));
    }

    public void testCreateSessionWithNonObjectNamespace_ReturnsBadRequest() {
        String path = CONTAINERS + "/" + containerId + "/memories/sessions";
        assertBadRequest(path, "{\"namespace\": \"x\"}");
        assertBadRequest(path, "{\"namespace\": [\"a\"]}");
    }

    public void testCreateContainerWithNonObjectParameters_ReturnsBadRequest() {
        assertBadRequest(CONTAINERS + "/_create", "{\"name\": \"c\", \"configuration\": {\"parameters\": \"x\"}}");
        assertBadRequest(CONTAINERS + "/_create", "{\"name\": \"c\", \"configuration\": {\"parameters\": [1]}}");
    }

    private void assertBadRequest(String path, String body) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), "POST", path, null, body, null));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("expecting token of type [START_OBJECT]"));
    }
}
