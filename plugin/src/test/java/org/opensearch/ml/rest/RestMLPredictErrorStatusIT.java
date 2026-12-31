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
 * Predict on a model that isn't deployed keeps each failure's own status instead of returning 404 for all of them (#5485).
 */
public class RestMLPredictErrorStatusIT extends MLCommonsRestTestCase {

    private static final String BATCH_INFERENCE_ENABLED = "plugins.ml_commons.offline_batch_inference_enabled";

    private static final String CONNECTOR = "{\"name\": \"predict status connector\", \"version\": 1, \"protocol\": \"http\","
        + " \"parameters\": {\"model\": \"gpt-4o\"}, \"credential\": {\"openAI_key\": \"key\"},"
        + " \"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\","
        + " \"url\": \"https://api.openai.com/v1/chat/completions\", \"request_body\": \"{}\"}]}";

    @After
    public void resetSettings() throws IOException {
        updateClusterSettings(BATCH_INFERENCE_ENABLED, null);
    }

    public void testPredictErrorsKeepTheirStatus() throws IOException, InterruptedException {
        String modelId = registerRemoteModel(CONNECTOR, "predict-status-model", false);
        String predict = "/_plugins/_ml/models/" + modelId + "/_predict";

        // A malformed body is the caller's error, not a missing model
        assertStatus(400, "POST", predict, "{\"parameters\": {\"a\": 1}, \"x\": }");

        updateClusterSettings(BATCH_INFERENCE_ENABLED, false);
        ResponseException e = assertStatus(403, "POST", "/_plugins/_ml/models/" + modelId + "/_batch_predict", "{\"parameters\": {}}");
        assertTrue(e.getMessage(), e.getMessage().contains("Offline Batch Inference is currently disabled"));

        // A model that doesn't exist is still a 404
        assertStatus(404, "POST", "/_plugins/_ml/models/missing-model-id/_predict", "{\"parameters\": {}}");
    }

    public void testPredictWithoutModelIndexIsNotFound() throws IOException {
        // Start without the model index, as on a new cluster where no model has been registered yet
        TestHelper.makeRequest(adminClient(), "DELETE", "/.plugins-ml-model?ignore_unavailable=true", null, "", null);

        ResponseException e = assertStatus(404, "POST", "/_plugins/_ml/models/missing-model-id/_predict", "{\"parameters\": {}}");
        assertTrue(e.getMessage(), e.getMessage().contains("Failed to find model"));
    }

    private ResponseException assertStatus(int status, String method, String uri, String body) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, status, e.getResponse().getStatusLine().getStatusCode());
        return e;
    }
}
