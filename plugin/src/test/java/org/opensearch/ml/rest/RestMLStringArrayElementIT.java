/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * An object, a nested array or null inside a string array of a request body returns 400, not 500.
 */
public class RestMLStringArrayElementIT extends MLCommonsRestTestCase {

    public void testNonStringArrayElementIsBadRequest() throws IOException {
        assertBadRequest("POST", "/_plugins/_ml/model_groups/_register", "{\"name\": \"g\", \"backend_roles\": [{}]}", "backend_roles");
        assertBadRequest("POST", "/_plugins/_ml/models/missing/_deploy", "{\"node_ids\": [{}]}", "node_ids");
        assertBadRequest("POST", "/_plugins/_ml/models/missing/_undeploy", "{\"node_ids\": [[\"a\"]]}", "node_ids");
        assertBadRequest("POST", "/_plugins/_ml/models/_undeploy", "{\"model_ids\": [null]}", "model_ids");
        assertBadRequest(
            "POST",
            "/_plugins/_ml/connectors/_create",
            "{\"name\": \"c\", \"version\": \"1\", \"protocol\": \"http\", \"backend_roles\": [{}]}",
            "backend_roles"
        );
        assertBadRequest(
            "POST",
            "/_plugins/_ml/models/_register",
            "{\"name\": \"m\", \"function_name\": \"remote\", \"connector_id\": \"x\", \"backend_roles\": [{}]}",
            "backend_roles"
        );
        assertBadRequest("POST", "/_plugins/_ml/memory_containers/_create", "{\"name\": \"mc\", \"backend_roles\": [{}]}", "backend_roles");
    }

    private void assertBadRequest(String method, String uri, String body, String field) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("[" + field + "] must contain only string values"));
    }
}
