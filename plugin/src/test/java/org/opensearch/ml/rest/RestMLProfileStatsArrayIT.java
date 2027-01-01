/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * Profile and stats return 400, not 500, when an ID array holds an object, an array or null.
 */
public class RestMLProfileStatsArrayIT extends MLCommonsRestTestCase {

    public void testNonScalarArrayElementIsBadRequest() throws IOException {
        assertBadRequest("/_plugins/_ml/profile", "{\"model_ids\": [\"a\", {}]}", "[model_ids]");
        assertBadRequest("/_plugins/_ml/profile", "{\"task_ids\": [[\"a\"]]}", "[task_ids]");
        assertBadRequest("/_plugins/_ml/profile", "{\"node_ids\": [null]}", "[node_ids]");
        assertBadRequest("/_plugins/_ml/stats", "{\"node_ids\": [{}]}", "[node_ids]");
        assertBadRequest("/_plugins/_ml/stats", "{\"models\": [[1]]}", "[models]");
        assertBadRequest("/_plugins/_ml/stats", "{\"target_stat_levels\": [{}]}", "[target_stat_levels]");
    }

    public void testScalarArrayElementsStillAccepted() throws IOException {
        TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/profile", null, "{\"model_ids\": [\"a\", 1]}", null);
        TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/stats", null, "{\"models\": [\"a\", 1]}", null);
    }

    private void assertBadRequest(String uri, String body, String field) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), "GET", uri, null, body, null));
        assertEquals(uri + " " + body, 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(field + " must contain only string values"));
    }
}
