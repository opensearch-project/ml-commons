/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import org.junit.After;
import org.junit.Before;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.utils.TestHelper;

public class RestMLGoogleCloudConnectorValidationIT extends MLCommonsRestTestCase {

    @Before
    public void enableVertexAIConnector() throws Exception {
        updateClusterSettings(MLCommonsSettings.ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED.getKey(), true);
    }

    @After
    public void resetVertexAIConnector() throws Exception {
        updateClusterSettings(MLCommonsSettings.ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED.getKey(), null);
    }

    /**
     * The batch_predict URL is resolved against the connector parameters, so it can carry a secret. Rejecting a URL without
     * a version segment must not echo it back.
     */
    public void testBatchPredictUrlWithoutVersionSegmentIsRejectedWithoutTheUrl() throws Exception {
        String createConnectorInput =
            """
                {
                  "name": "vertex batch connector",
                  "version": "1",
                  "protocol": "google_cloud",
                  "parameters": {
                    "location": "us-central1",
                    "api_key": "SECRET_VALUE"
                  },
                  "credential": {
                    "private_key": "pk",
                    "client_email": "sa@project.iam.gserviceaccount.com"
                  },
                  "actions": [
                    {
                      "action_type": "batch_predict",
                      "method": "POST",
                      "url": "https://${parameters.location}-aiplatform.googleapis.com/v2/projects/p/locations/l/batchPredictionJobs?key=${parameters.api_key}",
                      "request_body": "{}"
                    }
                  ]
                }
                """;

        ResponseException e = expectThrows(
            ResponseException.class,
            () -> TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/connectors/_create", null, createConnectorInput, null)
        );

        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        String body = TestHelper.httpEntityToString(e.getResponse().getEntity());
        assertTrue(body, body.contains("Vertex AI batch_predict endpoint must contain a '/v1/' or '/v1beta<N>/' path segment"));
        assertFalse(body, body.contains("SECRET_VALUE"));
        assertFalse(body, body.contains("batchPredictionJobs"));
    }
}
