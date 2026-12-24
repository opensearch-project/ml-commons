/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import static org.opensearch.ml.common.CommonValue.ML_CONFIG_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_INDEX_INSIGHT_CONFIG_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_INDEX_INSIGHT_STORAGE_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_TASK_INDEX;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.After;
import org.junit.Before;
import org.opensearch.client.Request;
import org.opensearch.client.ResponseException;
import org.opensearch.client.RestClient;
import org.opensearch.commons.rest.SecureRestClientBuilder;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.utils.TestHelper;

import com.google.common.collect.ImmutableList;

/**
 * Checks that ML Commons reaches its task and config indices as the plugin, so a user with ML permissions and no index
 * permissions can use the task and config APIs, while that user still cannot read those indices directly.
 */
public class SecureMLSystemIndexAccessIT extends MLCommonsRestTestCase {

    private static final String ML_USER = "ml_full_access_only";
    private static final String CONFIG_ID = "system_index_access_it_config";

    // api.openai.com is on the default trusted endpoint list; no test ever calls it.
    private static final String REGISTER_REMOTE_MODEL = "{\"name\":\"remote model\",\"function_name\":\"remote\","
        + "\"connector\":{\"name\":\"OpenAI Connector\",\"version\":1,\"protocol\":\"http\","
        + "\"parameters\":{\"endpoint\":\"api.openai.com\"},\"credential\":{\"openAI_key\":\"dummy-key\"},"
        + "\"actions\":[{\"action_type\":\"predict\",\"method\":\"POST\",\"url\":\"https://${parameters.endpoint}/v1/chat/completions\"}]}}";

    private RestClient mlUserClient;

    @Before
    public void setUpUser() throws IOException {
        if (!isHttps()) {
            throw new IllegalArgumentException("Secure Tests are running but HTTPS is not set");
        }
        String password = SecureMLRestIT.generatePassword(ML_USER);
        createUser(ML_USER, password, List.of());
        createRoleMapping("ml_full_access", List.of(ML_USER));
        mlUserClient = new SecureRestClientBuilder(getClusterHosts().toArray(new HttpHost[0]), isHttps(), ML_USER, password)
            .setSocketTimeout(60000)
            .build();
    }

    @After
    public void tearDownUser() throws IOException {
        mlUserClient.close();
        deleteUser(ML_USER);
        Request deleteConfig = new Request("DELETE", "/" + ML_CONFIG_INDEX + "/_doc/" + CONFIG_ID);
        deleteConfig.addParameter("ignore", "404");
        adminClient().performRequest(deleteConfig);
    }

    public void testRegisterGetAndDeleteTask() throws Exception {
        Map<String, Object> registerResponse = parseResponseToMap(
            TestHelper.makeRequest(mlUserClient, "POST", "/_plugins/_ml/models/_register", null, REGISTER_REMOTE_MODEL, null)
        );
        String taskId = (String) registerResponse.get("task_id");
        assertNotNull(registerResponse.toString(), taskId);

        assertBusy(() -> {
            Map<String, Object> task = parseResponseToMap(
                TestHelper.makeRequest(mlUserClient, "GET", "/_plugins/_ml/tasks/" + taskId, null, "", null)
            );
            assertEquals(task.toString(), MLTaskState.COMPLETED.name(), task.get("state"));
        }, 60, TimeUnit.SECONDS);

        assertDenied(() -> TestHelper.makeRequest(mlUserClient, "GET", "/" + ML_TASK_INDEX + "/_doc/" + taskId, null, "", null));

        Map<String, Object> deleteResponse = parseResponseToMap(
            TestHelper.makeRequest(mlUserClient, "DELETE", "/_plugins/_ml/tasks/" + taskId, null, "", null)
        );
        assertEquals("deleted", deleteResponse.get("result"));
        ResponseException notFound = expectThrows(
            ResponseException.class,
            () -> TestHelper.makeRequest(mlUserClient, "GET", "/_plugins/_ml/tasks/" + taskId, null, "", null)
        );
        assertEquals(RestStatus.NOT_FOUND.getStatus(), notFound.getResponse().getStatusLine().getStatusCode());
    }

    public void testGetConfig() throws Exception {
        Request putConfig = new Request("PUT", "/" + ML_CONFIG_INDEX + "/_doc/" + CONFIG_ID);
        putConfig.addParameter("refresh", "true");
        putConfig.setJsonEntity("{\"type\":\"os_chat_root_agent\",\"configuration\":{\"agent_id\":\"agent-id\"},\"create_time\":0}");
        adminClient().performRequest(putConfig);

        Map<String, Object> config = parseResponseToMap(
            TestHelper.makeRequest(mlUserClient, "GET", "/_plugins/_ml/config/" + CONFIG_ID, null, "", null)
        );
        assertEquals(config.toString(), "os_chat_root_agent", config.get("type"));

        assertDenied(() -> TestHelper.makeRequest(mlUserClient, "GET", "/" + ML_CONFIG_INDEX + "/_doc/" + CONFIG_ID, null, "", null));
    }

    public void testPutIndexInsightConfigCreatesItsIndices() throws Exception {
        TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_cluster/settings",
                null,
                "{\"persistent\":{\"plugins.ml_commons.index_insight_feature_enabled\":true}}",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );

        Map<String, Object> response = parseResponseToMap(
            TestHelper.makeRequest(client(), "PUT", "/_plugins/_ml/index_insight_config", null, "{\"is_enable\": true}", null)
        );

        assertEquals(response.toString(), true, response.get("acknowledged"));
        assertTrue(indexExistsWithAdminClient(ML_INDEX_INSIGHT_CONFIG_INDEX));
        assertTrue(indexExistsWithAdminClient(ML_INDEX_INSIGHT_STORAGE_INDEX));
    }

    private static void assertDenied(ThrowingRunnable request) {
        ResponseException e = expectThrows(ResponseException.class, request);
        assertEquals(RestStatus.FORBIDDEN.getStatus(), e.getResponse().getStatusLine().getStatusCode());
    }
}
