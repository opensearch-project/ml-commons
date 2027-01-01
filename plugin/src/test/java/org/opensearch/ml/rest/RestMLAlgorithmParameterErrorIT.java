/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.junit.Before;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMLAlgorithmParameterErrorIT extends MLCommonsRestTestCase {

    private static final String INDEX = "algorithm_parameter_error_it";
    private static final String QUERY = "\"input_query\": {\"_source\": [\"a\", \"b\", \"y\"], \"size\": 10}, \"input_index\": [\""
        + INDEX
        + "\"]";

    @Before
    public void indexData() throws IOException {
        String bulk = "{\"index\": {}}\n{\"a\": 1.0, \"b\": 2.0, \"y\": 3.0}\n"
            + "{\"index\": {}}\n{\"a\": 2.0, \"b\": 1.0, \"y\": 3.1}\n"
            + "{\"index\": {}}\n{\"a\": 5.0, \"b\": 5.0, \"y\": 10.0}\n"
            + "{\"index\": {}}\n{\"a\": 6.0, \"b\": 5.5, \"y\": 11.2}\n";
        TestHelper.makeRequest(client(), "POST", "/" + INDEX + "/_bulk?refresh=true", null, bulk, null);
    }

    public void testInvalidAlgorithmParameters_ReturnTheirOwnError() {
        assertBadRequest(
            "/_plugins/_ml/_train_predict/kmeans",
            "{\"parameters\": {\"centroids\": 0}, " + QUERY + "}",
            "K should be positive."
        );
        assertBadRequest(
            "/_plugins/_ml/_train/kmeans",
            "{\"parameters\": {\"iterations\": -1}, " + QUERY + "}",
            "Iterations should be positive."
        );
        assertBadRequest(
            "/_plugins/_ml/_train/linear_regression",
            "{\"parameters\": {\"target\": \"y\", \"learning_rate\": -1}, " + QUERY + "}",
            "Learning rate should not be negative."
        );
    }

    private void assertBadRequest(String path, String body, String message) {
        ResponseException e = expectThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), "POST", path, null, body, null));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
        assertFalse(e.getMessage(), e.getMessage().contains("Unsupported algorithm"));
    }
}
