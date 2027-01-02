/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.junit.After;
import org.junit.Before;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * Index insight APIs return 403 or 404 instead of 500 when index insight is disabled or not configured (#5462).
 */
public class RestMLIndexInsightStatusIT extends MLCommonsRestTestCase {

    private static final String INDEX = "index_insight_status_it";
    private static final String CONFIG = "/_plugins/_ml/index_insight_config";
    private static final String INSIGHT = "/_plugins/_ml/insights/" + INDEX + "/statistical_data";
    private static final String NOT_ENABLED_BY_CONFIG = "You are not enabled to use index insight yet";

    @Before
    public void createIndex() throws IOException {
        TestHelper
            .makeRequest(client(), "PUT", "/" + INDEX, null, "{\"mappings\": {\"properties\": {\"a\": {\"type\": \"keyword\"}}}}", null);
    }

    @After
    public void cleanUp() throws IOException {
        setFeatureEnabled(null);
        deleteIndexWithAdminClient(INDEX);
    }

    public void testFeatureDisabledIsForbidden() throws IOException {
        setFeatureEnabled(false);
        assertStatus("GET", CONFIG, null, 403, "index_insight_feature_enabled");
        assertStatus("PUT", CONFIG, "{\"is_enable\": true}", 403, "index_insight_feature_enabled");
        assertStatus("GET", INSIGHT, null, 403, "index_insight_feature_enabled");
    }

    public void testNotConfiguredOrDisabledByConfig() throws IOException {
        setFeatureEnabled(true);
        // Start with no saved config, as on a new cluster
        TestHelper.makeRequest(adminClient(), "DELETE", "/.plugins-ml-index-insight-config?ignore_unavailable=true", null, "", null);
        assertStatus("GET", CONFIG, null, 404, "Failed to get index insight config");
        assertStatus("GET", INSIGHT, null, 403, NOT_ENABLED_BY_CONFIG);

        TestHelper.makeRequest(client(), "PUT", CONFIG, null, "{\"is_enable\": false}", null);
        assertStatus("GET", INSIGHT, null, 403, NOT_ENABLED_BY_CONFIG);
    }

    private void setFeatureEnabled(Boolean enabled) throws IOException {
        String value = enabled == null ? "null" : enabled.toString();
        TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_cluster/settings",
                null,
                "{\"persistent\": {\"plugins.ml_commons.index_insight_feature_enabled\": " + value + "}}",
                null
            );
    }

    private void assertStatus(String method, String uri, String body, int status, String message) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, status, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
