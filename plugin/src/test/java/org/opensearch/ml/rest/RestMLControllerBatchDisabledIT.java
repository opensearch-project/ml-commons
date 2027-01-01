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
 * The controller APIs, and get and cancel task for a batch prediction task, return 403, not 500, while their feature
 * is disabled.
 */
public class RestMLControllerBatchDisabledIT extends MLCommonsRestTestCase {

    private static final String CONTROLLER_ENABLED = "plugins.ml_commons.controller_enabled";
    private static final String OFFLINE_BATCH_INFERENCE_ENABLED = "plugins.ml_commons.offline_batch_inference_enabled";

    @After
    public void resetSettings() throws IOException {
        updateClusterSettings(CONTROLLER_ENABLED, null);
        updateClusterSettings(OFFLINE_BATCH_INFERENCE_ENABLED, null);
    }

    public void testControllerApisForbiddenWhenControllerDisabled() throws IOException {
        updateClusterSettings(CONTROLLER_ENABLED, false);
        String message = "Controller is currently disabled";
        String body = "{\"user_rate_limiter\": {\"user1\": {\"limit\": 1, \"unit\": \"MINUTES\"}}}";

        assertForbidden("POST", "/_plugins/_ml/controllers/missing", body, message);
        assertForbidden("PUT", "/_plugins/_ml/controllers/missing", body, message);
        assertForbidden("GET", "/_plugins/_ml/controllers/missing", null, message);
        assertForbidden("DELETE", "/_plugins/_ml/controllers/missing", null, message);
    }

    public void testBatchTaskApisForbiddenWhenBatchInferenceDisabled() throws IOException {
        // A batch prediction task needs a remote batch job to create, so write the task document directly
        TestHelper
            .makeRequest(
                adminClient(),
                "PUT",
                "/.plugins-ml-task/_doc/batch_task?refresh=true",
                null,
                "{\"task_type\": \"BATCH_PREDICTION\", \"function_name\": \"REMOTE\", \"state\": \"RUNNING\", \"is_async\": true}",
                null
            );
        updateClusterSettings(OFFLINE_BATCH_INFERENCE_ENABLED, false);
        String message = "Offline Batch Inference is currently disabled";

        assertForbidden("GET", "/_plugins/_ml/tasks/batch_task", null, message);
        assertForbidden("POST", "/_plugins/_ml/tasks/batch_task/_cancel", null, message);
    }

    private void assertForbidden(String method, String uri, String body, String message) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, 403, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
