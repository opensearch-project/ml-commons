/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.junit.After;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * The conversation memory APIs, including get traces, return 403, not 500, while the memory feature is disabled (#5479).
 */
public class RestMemoryDisabledIT extends MLCommonsRestTestCase {

    private static final String MEMORY_FEATURE_ENABLED = "plugins.ml_commons.memory_feature_enabled";
    private static final String MESSAGE = "The Conversation Memory feature is not enabled";

    @After
    public void resetSettings() throws IOException {
        updateClusterSettings(MEMORY_FEATURE_ENABLED, null);
    }

    public void testConversationMemoryApisForbiddenWhenDisabled() throws IOException {
        updateClusterSettings(MEMORY_FEATURE_ENABLED, false);
        String matchAll = "{\"query\": {\"match_all\": {}}}";

        assertForbidden("POST", "/_plugins/_ml/memory", "{\"name\": \"c1\"}");
        assertForbidden("GET", "/_plugins/_ml/memory", null);
        assertForbidden("GET", "/_plugins/_ml/memory/missing", null);
        assertForbidden("PUT", "/_plugins/_ml/memory/missing", "{\"name\": \"c2\"}");
        assertForbidden("DELETE", "/_plugins/_ml/memory/missing", null);
        assertForbidden("POST", "/_plugins/_ml/memory/_search", matchAll);
        assertForbidden("POST", "/_plugins/_ml/memory/missing/messages", "{\"input\": \"q\"}");
        assertForbidden("GET", "/_plugins/_ml/memory/missing/messages", null);
        assertForbidden("POST", "/_plugins/_ml/memory/missing/_search", matchAll);
        assertForbidden("GET", "/_plugins/_ml/memory/message/missing", null);
        assertForbidden("PUT", "/_plugins/_ml/memory/message/missing", "{\"additional_info\": {\"a\": \"b\"}}");
        assertForbidden("GET", "/_plugins/_ml/memory/message/missing/traces", null);
    }

    private void assertForbidden(String method, String uri, String body) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, 403, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(MESSAGE));
    }
}
