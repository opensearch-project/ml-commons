/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMLMemoryContainerBlankNameIT extends MLCommonsRestTestCase {

    private static final String CONTAINERS = "/_plugins/_ml/memory_containers";

    public void testBlankName_ReturnsBadRequest() throws IOException {
        assertBadRequest("POST", CONTAINERS + "/_create", "{\"name\": \"\"}");
        assertBadRequest("POST", CONTAINERS + "/_create", "{\"name\": \"   \"}");

        Response response = TestHelper.makeRequest(client(), "POST", CONTAINERS + "/_create", null, "{\"name\": \"mc1\"}", null);
        String path = CONTAINERS + "/" + parseResponseToMap(response).get("memory_container_id");
        assertBadRequest("PUT", path, "{\"name\": \"\"}");
        assertBadRequest("PUT", path, "{\"name\": \"   \"}");

        TestHelper.makeRequest(client(), "PUT", path, null, "{\"description\": \"updated\"}", null);
        assertEquals("mc1", parseResponseToMap(TestHelper.makeRequest(client(), "GET", path, null, "", null)).get("name"));
    }

    private void assertBadRequest(String method, String path, String body) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, path, null, body, null));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("name can't be blank"));
    }
}
