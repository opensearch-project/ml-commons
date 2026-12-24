/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUpdateModelGroupConcurrentRegisterIT extends MLCommonsRestTestCase {

    private static final int ROUNDS = 40;
    private static final int REGISTER_THREADS = 1;
    private static final int UPDATE_THREADS = 4;

    private static final String CONNECTOR = "{\"name\": \"group race connector\", \"version\": 1, \"protocol\": \"http\", "
        + "\"parameters\": {\"endpoint\": \"api.openai.com\"}, \"credential\": {\"openAI_key\": \"k\"}, "
        + "\"actions\": [{\"action_type\": \"predict\", \"method\": \"POST\", "
        + "\"url\": \"https://${parameters.endpoint}/v1/chat/completions\", "
        + "\"headers\": {\"Authorization\": \"Bearer ${credential.openAI_key}\"}, \"request_body\": \"{}\"}]}";

    /**
     * Updating a model group while models are registered in it must not move the group's latest_version back. Otherwise a
     * later registration reuses a version number that a model in the group already has.
     */
    public void testUpdatingAModelGroupDuringRegistrationsKeepsItsLatestVersion() throws Exception {
        String connectorId = registerConnector(CONNECTOR);
        String groupName = "group-race-" + randomAlphaOfLength(8).toLowerCase();
        Response groupResponse = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/model_groups/_register", null, "{\"name\": \"" + groupName + "\"}", null);
        String modelGroupId = (String) parseResponseToMap(groupResponse).get("model_group_id");

        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < REGISTER_THREADS; t++) {
            int thread = t;
            threads.add(new Thread(() -> {
                for (int r = 0; r < ROUNDS; r++) {
                    int i = thread * ROUNDS + r;
                    try {
                        TestHelper
                            .makeRequest(
                                client(),
                                "POST",
                                "/_plugins/_ml/models/_register",
                                null,
                                "{\"name\": \"race-model-"
                                    + i
                                    + "\", \"function_name\": \"remote\", \"model_group_id\": \""
                                    + modelGroupId
                                    + "\", \"connector_id\": \""
                                    + connectorId
                                    + "\"}",
                                null
                            );
                    } catch (ResponseException e) {
                        // A registration that loses a version conflict on the model group fails; that is fine here.
                    } catch (Throwable e) {
                        failure.compareAndSet(null, e);
                    }
                }
            }));
        }
        for (int t = 0; t < UPDATE_THREADS; t++) {
            int thread = t;
            threads.add(new Thread(() -> {
                for (int r = 0; r < ROUNDS; r++) {
                    int i = thread * ROUNDS + r;
                    try {
                        TestHelper
                            .makeRequest(
                                client(),
                                "PUT",
                                "/_plugins/_ml/model_groups/" + modelGroupId,
                                null,
                                "{\"name\": \"" + groupName + "-" + i + "\"}",
                                null
                            );
                    } catch (ResponseException e) {
                        // An update that loses a version conflict fails; that is fine here.
                    } catch (Throwable e) {
                        failure.compareAndSet(null, e);
                    }
                }
            }));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertNull(String.valueOf(failure.get()), failure.get());

        List<Integer> versions = modelVersions(modelGroupId);
        assertFalse("no model was registered", versions.isEmpty());
        Set<Integer> distinct = new HashSet<>(versions);
        assertEquals("duplicate model versions " + versions, versions.size(), distinct.size());
        int maxVersion = versions.stream().mapToInt(Integer::intValue).max().getAsInt();

        Response getGroup = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/model_groups/" + modelGroupId, null, "", null);
        int latestVersion = ((Number) parseResponseToMap(getGroup).get("latest_version")).intValue();
        assertEquals("model versions " + versions, maxVersion, latestVersion);
    }

    @SuppressWarnings("unchecked")
    private List<Integer> modelVersions(String modelGroupId) throws Exception {
        String query = "{\"size\": 1000, \"_source\": [\"model_version\"], \"query\": {\"term\": {\"model_group_id\": \""
            + modelGroupId
            + "\"}}}";
        Response response = TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/models/_search", null, query, null);
        Map<String, Object> hits = (Map<String, Object>) parseResponseToMap(response).get("hits");
        List<Integer> versions = new ArrayList<>();
        for (Object hit : (List<Object>) hits.get("hits")) {
            Map<String, Object> source = (Map<String, Object>) ((Map<String, Object>) hit).get("_source");
            versions.add(Integer.parseInt(source.get("model_version").toString()));
        }
        return versions;
    }
}
