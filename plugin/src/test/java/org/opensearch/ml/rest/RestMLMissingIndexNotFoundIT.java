/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * An unknown model or task ID gets a 404 even before the first model or task exists (#5464).
 */
public class RestMLMissingIndexNotFoundIT extends MLCommonsRestTestCase {

    public void testUnknownIdIsNotFoundWithoutIndex() throws IOException {
        // Start without the model and task indices, as on a new cluster
        TestHelper.makeRequest(adminClient(), "DELETE", "/.plugins-ml-model,.plugins-ml-task?ignore_unavailable=true", null, "", null);

        assertNotFound("POST", "/_plugins/_ml/models/missing/_deploy", null, "Failed to find model");
        assertNotFound("POST", "/_plugins/_ml/models/missing/_undeploy", null, "Failed to find model");
        assertNotFound("PUT", "/_plugins/_ml/models/missing", "{\"name\": \"x\"}", "Failed to find model");
        assertNotFound("POST", "/_plugins/_ml/tasks/missing/_cancel", null, "Fail to find task");
        assertNotFound("POST", "/_plugins/_ml/models/missing/upload_chunk/0", "abc", "Failed to find model");
    }

    private void assertNotFound(String method, String uri, String body, String message) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, 404, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
