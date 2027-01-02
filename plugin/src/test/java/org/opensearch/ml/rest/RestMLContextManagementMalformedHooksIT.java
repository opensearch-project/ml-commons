/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMLContextManagementMalformedHooksIT extends MLCommonsRestTestCase {

    private static final String TEMPLATE_PATH = "/_plugins/_ml/context_management/malformed_hooks_template";

    public void testCreateTemplateWithMalformedHooks_ReturnsBadRequest() {
        assertBadRequest("POST", TEMPLATE_PATH, "{\"hooks\": \"x\"}", "START_OBJECT");
        assertBadRequest("POST", TEMPLATE_PATH, "{\"hooks\": {\"PRE_LLM\": \"x\"}}", "START_ARRAY");
        assertBadRequest("POST", TEMPLATE_PATH, "{\"hooks\": {\"PRE_LLM\": [\"x\"]}}", "START_OBJECT");
        assertBadRequest(
            "POST",
            TEMPLATE_PATH,
            "{\"hooks\": {\"PRE_LLM\": [{\"type\": \"SlidingWindowManager\", \"config\": \"x\"}]}}",
            "START_OBJECT"
        );
    }

    public void testUpdateTemplateWithMalformedHooks_ReturnsBadRequest() throws IOException {
        TestHelper
            .makeRequest(
                client(),
                "POST",
                TEMPLATE_PATH,
                null,
                "{\"hooks\": {\"PRE_LLM\": [{\"type\": \"SlidingWindowManager\", \"config\": {\"max_messages\": 5}}]}}",
                null
            );

        assertBadRequest("PUT", TEMPLATE_PATH, "{\"hooks\": {\"PRE_LLM\": \"x\"}}", "START_ARRAY");
    }

    public void testRegisterAgentWithMalformedContextManagement_ReturnsBadRequest() {
        assertBadRequest(
            "POST",
            "/_plugins/_ml/agents/_register",
            "{\"name\": \"a\", \"type\": \"flow\", \"tools\": [{\"type\": \"ListIndexTool\"}], \"context_management\": \"x\"}",
            "START_OBJECT"
        );
    }

    private void assertBadRequest(String method, String path, String body, String token) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, path, null, body, null));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("expecting token of type [" + token + "]"));
    }
}
