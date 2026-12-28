/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Locale;

import org.junit.After;
import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * Invalid anomaly localization input gets a 400 instead of no response or a 500 (#5456).
 */
public class RestMLAnomalyLocalizationInputIT extends MLCommonsRestTestCase {

    private static final String INDEX = "anomaly_localization_input_it";
    private static final String URI = "/_plugins/_ml/_execute/anomaly_localization";
    private static final String FIELDS = "\"attribute_field_names\": [\"host\"], \"time_field_name\": \"t\", "
        + "\"start_time\": 1000000, \"end_time\": 1020000";
    private static final String AGGREGATIONS = "\"aggregations\": [{\"sum\": {\"sum\": {\"field\": \"v\"}}}]";

    @Before
    public void indexData() throws IOException {
        TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/" + INDEX,
                null,
                "{\"mappings\": {\"properties\": {\"t\": {\"type\": \"date\", \"format\": \"epoch_millis\"}, "
                    + "\"host\": {\"type\": \"keyword\"}, \"v\": {\"type\": \"double\"}}}}",
                null
            );
        StringBuilder bulk = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            bulk
                .append("{\"index\": {}}\n")
                .append(
                    String.format(Locale.ROOT, "{\"t\": %d, \"host\": \"h%d\", \"v\": %d}\n", 1000000 + i * 1000, i % 3, i < 10 ? 1 : i)
                );
        }
        TestHelper.makeRequest(client(), "POST", "/" + INDEX + "/_bulk?refresh=true", null, bulk.toString(), null);
    }

    @After
    public void deleteData() throws IOException {
        deleteIndexWithAdminClient(INDEX);
    }

    public void testValidInputSucceeds() throws IOException {
        Response response = execute(
            "{\"index_name\": \"" + INDEX + "\", " + FIELDS + ", " + AGGREGATIONS + ", \"min_time_interval\": 5000, \"num_outputs\": 3}"
        );
        assertEquals(200, response.getStatusLine().getStatusCode());
    }

    public void testInvalidInputIsBadRequest() {
        String index = "\"index_name\": \"" + INDEX + "\", ";
        assertBadRequest("{}", "index_name can't be null or blank");
        assertBadRequest(
            "{" + index + FIELDS + ", \"aggregations\": [], \"min_time_interval\": 5000, \"num_outputs\": 3}",
            "aggregations can't be empty"
        );
        assertBadRequest("{" + FIELDS + ", " + AGGREGATIONS + ", \"min_time_interval\": 5000, \"num_outputs\": 3}", "index_name");
        assertBadRequest(
            "{" + index + FIELDS + ", " + AGGREGATIONS + ", \"min_time_interval\": 0, \"num_outputs\": 3}",
            "min_time_interval must be positive"
        );
        assertBadRequest("{" + index + FIELDS + ", " + AGGREGATIONS + ", \"min_time_interval\": 5000}", "num_outputs must be positive");
    }

    private Response execute(String body) throws IOException {
        return TestHelper.makeRequest(client(), "POST", URI, null, body, null);
    }

    private void assertBadRequest(String body, String message) {
        ResponseException e = expectThrows(ResponseException.class, () -> execute(body));
        assertEquals(e.getMessage(), 400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
