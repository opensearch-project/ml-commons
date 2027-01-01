/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import static org.opensearch.client.RestClientBuilder.DEFAULT_MAX_CONN_PER_ROUTE;
import static org.opensearch.client.RestClientBuilder.DEFAULT_MAX_CONN_TOTAL;
import static org.opensearch.commons.ConfigConstants.OPENSEARCH_SECURITY_SSL_HTTP_ENABLED;
import static org.opensearch.commons.ConfigConstants.OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_FILEPATH;
import static org.opensearch.commons.ConfigConstants.OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_KEYPASSWORD;
import static org.opensearch.commons.ConfigConstants.OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_PASSWORD;
import static org.opensearch.commons.ConfigConstants.OPENSEARCH_SECURITY_SSL_HTTP_PEMCERT_FILEPATH;
import static org.opensearch.ml.common.MLTask.FUNCTION_NAME_FIELD;
import static org.opensearch.ml.common.MLTask.MODEL_ID_FIELD;
import static org.opensearch.ml.common.MLTask.STATE_FIELD;
import static org.opensearch.ml.common.MLTask.TASK_ID_FIELD;
import static org.opensearch.ml.stats.MLNodeLevelStat.ML_FAILURE_COUNT;
import static org.opensearch.ml.stats.MLNodeLevelStat.ML_REQUEST_COUNT;
import static org.opensearch.ml.utils.TestData.SENTENCE_TRANSFORMER_MODEL_URL;
import static org.opensearch.ml.utils.TestData.trainModelDataJson;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import javax.management.MBeanServerInvocationHandler;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManager;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.ParseException;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.http.nio.ssl.TlsStrategy;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.apache.hc.core5.util.Timeout;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.opensearch.client.Request;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.client.RestClient;
import org.opensearch.client.RestClientBuilder;
import org.opensearch.common.io.PathUtils;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.unit.TimeValue;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.commons.rest.SecureRestClientBuilder;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.DeprecationHandler;
import org.opensearch.core.xcontent.MediaType;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.common.agent.MLAgent;
import org.opensearch.ml.common.agent.MLToolSpec;
import org.opensearch.ml.common.dataset.MLInputDataset;
import org.opensearch.ml.common.dataset.SearchQueryInputDataset;
import org.opensearch.ml.common.dataset.TextDocsInputDataSet;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.input.parameter.MLAlgoParams;
import org.opensearch.ml.common.model.MLModelConfig;
import org.opensearch.ml.common.model.MLModelFormat;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.model.TextEmbeddingModelConfig;
import org.opensearch.ml.common.transport.model_group.MLRegisterModelGroupInput;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupInput;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.ml.stats.ActionName;
import org.opensearch.ml.stats.MLActionLevelStat;
import org.opensearch.ml.utils.TestData;
import org.opensearch.ml.utils.TestHelper;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.test.rest.OpenSearchRestTestCase;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.gson.Gson;
import com.google.gson.JsonArray;

import lombok.extern.log4j.Log4j2;

@Log4j2
public abstract class MLCommonsRestTestCase extends OpenSearchRestTestCase {
    protected Gson gson = new Gson();
    // Register tasks download the model over the network, which can take more than 20 seconds on a slow CI runner.
    // waitForTask returns as soon as the task finishes, so a longer cap only delays a task that is stuck.
    public static long CUSTOM_MODEL_TIMEOUT = 60_000; // 60 seconds

    /**
     * We need to be able to dump the jacoco coverage before cluster is shut down.
     * Connects via JMX to the test cluster and dumps execution data to file.
     */
    @AfterClass
    public static void dumpCoverage() throws IOException, MalformedObjectNameException {
        String jacocoBuildPath = System.getProperty("jacoco.dir");
        if (org.opensearch.core.common.Strings.isNullOrEmpty(jacocoBuildPath)) {
            return;
        }
        String serverUrl = System.getProperty("jmx.serviceUrl");
        if (serverUrl == null) {
            log.error("Failed to dump coverage because JMX Service URL is null");
            throw new IllegalArgumentException("JMX Service URL is null");
        }
        if (!serverUrl.contains("127.0.0.1") && !serverUrl.contains("localhost")) {
            throw new IllegalArgumentException("JMX Service URL must point to localhost, got: " + serverUrl);
        }
        try (JMXConnector connector = JMXConnectorFactory.connect(new JMXServiceURL(serverUrl))) {
            IProxy proxy = MBeanServerInvocationHandler
                .newProxyInstance(connector.getMBeanServerConnection(), new ObjectName("org.jacoco:type=Runtime"), IProxy.class, false);
            Path path = Path.of(jacocoBuildPath, "integTest.exec").toAbsolutePath().normalize();
            Files.write(path, proxy.getExecutionData(false));
        } catch (Exception ex) {
            log.error("Failed to dump coverage: ", ex);
            throw new RuntimeException("Failed to dump coverage: " + ex);
        }
    }

    public interface IProxy {
        byte[] getExecutionData(boolean reset);

        void dump(boolean reset);

        void reset();
    }

    protected boolean isHttps() {
        boolean isHttps = Optional.ofNullable(System.getProperty("https")).map("true"::equalsIgnoreCase).orElse(false);
        if (isHttps) {
            // currently only external cluster is supported for security enabled testing
            if (!Optional.ofNullable(System.getProperty("tests.rest.cluster")).isPresent()) {
                throw new RuntimeException("cluster url should be provided for security enabled testing");
            }
        }

        return isHttps;
    }

    protected void updateClusterSettings(String settingKey, Object value) throws IOException {
        XContentBuilder builder = XContentFactory
            .jsonBuilder()
            .startObject()
            .startObject("persistent")
            .field(settingKey, value)
            .endObject()
            .endObject();
        Response response = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "_cluster/settings",
                null,
                builder.toString(),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );

        assertEquals(RestStatus.OK, RestStatus.fromCode(response.getStatusLine().getStatusCode()));
    }

    @Before
    public void setupSettings() throws IOException {
        Response response = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "_cluster/settings",
                null,
                "{\"persistent\":{\"plugins.ml_commons.only_run_on_ml_node\":false}}",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );
        assertEquals(200, response.getStatusLine().getStatusCode());

        response = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "_cluster/settings",
                null,
                "{\"persistent\":{\"plugins.ml_commons.allow_registering_model_via_url\":true}}",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );
        assertEquals(200, response.getStatusLine().getStatusCode());

        response = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "_cluster/settings",
                null,
                "{\"persistent\":{\"plugins.ml_commons.allow_registering_model_via_local_file\":true}}",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );
        assertEquals(200, response.getStatusLine().getStatusCode());

        String jsonEntity = "{\n"
            + "  \"persistent\" : {\n"
            + "    \"plugins.ml_commons.jvm_heap_memory_threshold\" : 100, \n"
            + "    \"plugins.ml_commons.native_memory_threshold\" : 100, \n"
            + "    \"plugins.ml_commons.disk_free_space_threshold\" : 0 \n"
            + "  }\n"
            + "}";
        response = TestHelper
            .makeRequest(client(), "PUT", "_cluster/settings", ImmutableMap.of(), TestHelper.toHttpEntity(jsonEntity), null);
        assertEquals(200, response.getStatusLine().getStatusCode());
    }

    @Override
    protected String getProtocol() {
        return isHttps() ? "https" : "http";
    }

    @Override
    protected Settings restAdminSettings() {
        return Settings
            .builder()
            // disable the warning exception for admin client since it's only used for cleanup.
            .put("strictDeprecationMode", false)
            .put("http.port", 9200)
            .put(OPENSEARCH_SECURITY_SSL_HTTP_ENABLED, isHttps())
            .put(OPENSEARCH_SECURITY_SSL_HTTP_PEMCERT_FILEPATH, "sample.pem")
            .put(OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_FILEPATH, "test-kirk.jks")
            .put(OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_PASSWORD, "changeit")
            .put(OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_KEYPASSWORD, "changeit")
            .build();
    }

    // Utility fn for deleting indices. Should only be used when not allowed in a regular context
    // (e.g., deleting system indices)
    protected static void deleteIndexWithAdminClient(String name) throws IOException {
        Request request = new Request("DELETE", "/" + name);
        adminClient().performRequest(request);
    }

    // Utility fn for checking if an index exists. Should only be used when not allowed in a regular context
    // (e.g., checking existence of system indices)
    protected static boolean indexExistsWithAdminClient(String indexName) throws IOException {
        Request request = new Request("HEAD", "/" + indexName);
        Response response = adminClient().performRequest(request);
        return RestStatus.OK.getStatus() == response.getStatusLine().getStatusCode();
    }

    @Override
    protected RestClient buildClient(Settings settings, HttpHost[] hosts) throws IOException {
        boolean strictDeprecationMode = settings.getAsBoolean("strictDeprecationMode", true);
        RestClientBuilder builder = RestClient.builder(hosts);
        if (isHttps()) {
            String keystore = settings.get(OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_FILEPATH);
            if (Objects.nonNull(keystore)) {
                URI uri = null;
                try {
                    uri = this.getClass().getClassLoader().getResource("security/sample.pem").toURI();
                } catch (URISyntaxException e) {
                    throw new RuntimeException(e);
                }
                Path configPath = PathUtils.get(uri).getParent().toAbsolutePath();
                return new SecureRestClientBuilder(settings, configPath).build();
            } else {
                configureHttpsClient(builder, settings);
                builder.setStrictDeprecationMode(strictDeprecationMode);
                return builder.build();
            }

        } else {
            configureClient(builder, settings);
            builder.setStrictDeprecationMode(strictDeprecationMode);
            return builder.build();
        }

    }

    @SuppressWarnings("unchecked")
    @After
    protected void wipeAllODFEIndices() throws IOException {
        Response response = adminClient().performRequest(new Request("GET", "/_cat/indices?format=json&expand_wildcards=all"));
        MediaType xContentType = MediaType.fromMediaType(response.getEntity().getContentType());
        try (
            XContentParser parser = xContentType
                .xContent()
                .createParser(
                    NamedXContentRegistry.EMPTY,
                    DeprecationHandler.THROW_UNSUPPORTED_OPERATION,
                    response.getEntity().getContent()
                )
        ) {
            XContentParser.Token token = parser.nextToken();
            List<Map<String, Object>> parserList = null;
            if (token == XContentParser.Token.START_ARRAY) {
                parserList = parser.listOrderedMap().stream().map(obj -> (Map<String, Object>) obj).collect(Collectors.toList());
            } else {
                parserList = Collections.singletonList(parser.mapOrdered());
            }

            for (Map<String, Object> index : parserList) {
                String indexName = (String) index.get("index");
                if (indexName != null && !".opendistro_security".equals(indexName) && !".plugins-ml-config".equals(indexName)) {
                    adminClient().performRequest(new Request("DELETE", "/" + indexName));
                }
            }
        }
    }

    protected static void configureHttpsClient(RestClientBuilder builder, Settings settings) throws IOException {
        Map<String, String> headers = ThreadContext.buildDefaultHeaders(settings);
        Header[] defaultHeaders = new Header[headers.size()];
        int i = 0;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            defaultHeaders[i++] = new BasicHeader(entry.getKey(), entry.getValue());
        }
        builder.setDefaultHeaders(defaultHeaders);
        builder.setHttpClientConfigCallback(httpClientBuilder -> {
            String userName = Optional
                .ofNullable(System.getProperty("user"))
                .orElseThrow(() -> new RuntimeException("user name is missing"));
            String password = Optional
                .ofNullable(System.getProperty("password"))
                .orElseThrow(() -> new RuntimeException("password is missing"));
            BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
            credentialsProvider.setCredentials(new AuthScope(null, -1), new UsernamePasswordCredentials(userName, password.toCharArray()));
            try {
                final TlsStrategy tlsStrategy = ClientTlsStrategyBuilder
                    .create()
                    .setHostnameVerifier(NoopHostnameVerifier.INSTANCE)
                    .setSslContext(SSLContextBuilder.create().loadTrustMaterial(null, (chains, authType) -> true).build())
                    .build();
                final PoolingAsyncClientConnectionManager connectionManager = PoolingAsyncClientConnectionManagerBuilder
                    .create()
                    .setMaxConnPerRoute(DEFAULT_MAX_CONN_PER_ROUTE)
                    .setMaxConnTotal(DEFAULT_MAX_CONN_TOTAL)
                    .setTlsStrategy(tlsStrategy)
                    .build();
                return httpClientBuilder.setDefaultCredentialsProvider(credentialsProvider).setConnectionManager(connectionManager);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        final String socketTimeoutString = settings.get(CLIENT_SOCKET_TIMEOUT);
        final TimeValue socketTimeout = TimeValue
            .parseTimeValue(socketTimeoutString == null ? "60s" : socketTimeoutString, CLIENT_SOCKET_TIMEOUT);
        builder
            .setRequestConfigCallback(conf -> conf.setResponseTimeout(Timeout.ofMilliseconds(Math.toIntExact(socketTimeout.getMillis()))));
        if (settings.hasValue(CLIENT_PATH_PREFIX)) {
            builder.setPathPrefix(settings.get(CLIENT_PATH_PREFIX));
        }
    }

    /**
     * wipeAllIndices won't work since it cannot delete security index. Use wipeAllODFEIndices instead.
     */
    @Override
    protected boolean preserveIndicesUponCompletion() {
        return true;
    }

    protected Response ingestIrisData(String indexName) throws IOException, ParseException {
        String irisDataIndexMapping = "";
        TestHelper
            .makeRequest(
                client(),
                "PUT",
                indexName,
                null,
                TestHelper.toHttpEntity(irisDataIndexMapping),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, "Kibana"))
            );

        Response statsResponse = TestHelper.makeRequest(client(), "GET", indexName, ImmutableMap.of(), "", null);
        assertEquals(RestStatus.OK, TestHelper.restStatus(statsResponse));
        String result = EntityUtils.toString(statsResponse.getEntity());
        assertTrue(result.contains(indexName));

        Response bulkResponse = TestHelper
            .makeRequest(
                client(),
                "POST",
                "_bulk?refresh=true",
                null,
                TestHelper.toHttpEntity(TestData.IRIS_DATA.replaceAll("iris_data", indexName)),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );

        statsResponse = TestHelper.makeRequest(client(), "GET", indexName, ImmutableMap.of(), "", null);
        assertEquals(RestStatus.OK, TestHelper.restStatus(statsResponse));

        assertEquals(RestStatus.OK, TestHelper.restStatus(statsResponse));
        return bulkResponse;
    }

    protected void validateStats(
        FunctionName functionName,
        ActionName actionName,
        int expectedMinimumTotalFailureCount,
        int expectedMinimumTotalAlgoFailureCount,
        int expectedMinimumTotalRequestCount,
        int expectedMinimumTotalAlgoRequestCount
    ) throws IOException {
        Response statsResponse = TestHelper.makeRequest(client(), "GET", "_plugins/_ml/stats", null, "", null);
        Map<String, Object> map = parseResponseToMap(statsResponse);
        int totalFailureCount = 0;
        int totalAlgoFailureCount = 0;
        int totalRequestCount = 0;
        int totalAlgoRequestCount = 0;
        Map<String, Object> allNodeStats = (Map<String, Object>) map.get("nodes");
        for (String key : allNodeStats.keySet()) {
            Map<String, Object> nodeStatsMap = (Map<String, Object>) allNodeStats.get(key);
            String statKey = ML_FAILURE_COUNT.name().toLowerCase(Locale.ROOT);
            if (nodeStatsMap.containsKey(statKey)) {
                totalFailureCount += (Double) nodeStatsMap.get(statKey);
            }
            statKey = ML_REQUEST_COUNT.name().toLowerCase(Locale.ROOT);
            if (nodeStatsMap.containsKey(statKey)) {
                totalRequestCount += (Double) nodeStatsMap.get(statKey);
            }
            Map<String, Object> allAlgoStats = (Map<String, Object>) nodeStatsMap.get("algorithms");
            statKey = functionName.name().toLowerCase(Locale.ROOT);
            if (allAlgoStats.containsKey(statKey)) {
                Map<String, Object> allActionStats = (Map<String, Object>) allAlgoStats.get(statKey);
                String actionKey = actionName.name().toLowerCase(Locale.ROOT);
                Map<String, Object> actionStats = (Map<String, Object>) allActionStats.get(actionKey);
                // Another action of this algorithm, such as train, may have run before this one ever did.
                if (actionStats == null) {
                    continue;
                }

                String actionStatKey = MLActionLevelStat.ML_ACTION_FAILURE_COUNT.name().toLowerCase(Locale.ROOT);
                if (actionStats.containsKey(actionStatKey)) {
                    totalAlgoFailureCount += (Double) actionStats.get(actionStatKey);
                }
                actionStatKey = MLActionLevelStat.ML_ACTION_REQUEST_COUNT.name().toLowerCase(Locale.ROOT);
                if (actionStats.containsKey(actionStatKey)) {
                    totalAlgoRequestCount += (Double) actionStats.get(actionStatKey);
                }
            }
        }
        assertTrue(totalFailureCount >= expectedMinimumTotalFailureCount);
        assertTrue(totalAlgoFailureCount >= expectedMinimumTotalAlgoFailureCount);
        assertTrue(totalRequestCount >= expectedMinimumTotalRequestCount);
        assertTrue(totalAlgoRequestCount >= expectedMinimumTotalAlgoRequestCount);
    }

    protected Response ingestModelData() throws IOException {
        Response trainModelResponse = TestHelper
            .makeRequest(client(), "POST", "_plugins/_ml/_train/sample_algo", null, TestHelper.toHttpEntity(trainModelDataJson()), null);
        HttpEntity entity = trainModelResponse.getEntity();
        assertNotNull(trainModelResponse);
        return trainModelResponse;
    }

    public void trainAsyncWithSample(Consumer<Map<String, Object>> consumer, boolean async) throws IOException, InterruptedException {
        String endpoint = "/_plugins/_ml/_train/sample_algo";
        if (async) {
            endpoint += "?async=true";
        }
        Response response = TestHelper
            .makeRequest(client(), "POST", endpoint, ImmutableMap.of(), TestHelper.toHttpEntity(trainModelDataJson()), null);
        TimeUnit.SECONDS.sleep(5);
        verifyResponse(consumer, response);
    }

    public Response createIndexRole(String role, String index) throws IOException {
        return TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_opendistro/_security/api/roles/" + role,
                null,
                TestHelper
                    .toHttpEntity(
                        "{\n"
                            + "\"cluster_permissions\": [\n"
                            + "],\n"
                            + "\"index_permissions\": [\n"
                            + "{\n"
                            + "\"index_patterns\": [\n"
                            + "\""
                            + index
                            + "\"\n"
                            + "],\n"
                            + "\"dls\": \"\",\n"
                            + "\"fls\": [],\n"
                            + "\"masked_fields\": [],\n"
                            + "\"allowed_actions\": [\n"
                            + "\"crud\",\n"
                            + "\"indices:admin/create\"\n"
                            + "]\n"
                            + "}\n"
                            + "],\n"
                            + "\"tenant_permissions\": []\n"
                            + "}"
                    ),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, "Kibana"))
            );
    }

    public Response createSearchRole(String role, String index) throws IOException {
        return TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_opendistro/_security/api/roles/" + role,
                null,
                TestHelper
                    .toHttpEntity(
                        "{\n"
                            + "\"cluster_permissions\": [\n"
                            + "],\n"
                            + "\"index_permissions\": [\n"
                            + "{\n"
                            + "\"index_patterns\": [\n"
                            + "\""
                            + index
                            + "\"\n"
                            + "],\n"
                            + "\"dls\": \"\",\n"
                            + "\"fls\": [],\n"
                            + "\"masked_fields\": [],\n"
                            + "\"allowed_actions\": [\n"
                            + "\"indices:data/read/search\"\n"
                            + "]\n"
                            + "}\n"
                            + "],\n"
                            + "\"tenant_permissions\": []\n"
                            + "}"
                    ),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, "Kibana"))
            );
    }

    public Response createUser(String name, String password, List<String> backendRoles) throws IOException {
        JsonArray backendRolesString = new JsonArray();
        for (int i = 0; i < backendRoles.size(); i++) {
            backendRolesString.add(backendRoles.get(i));
        }
        return TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_opendistro/_security/api/internalusers/" + name,
                null,
                TestHelper
                    .toHttpEntity(
                        " {\n"
                            + "\"password\": \""
                            + password
                            + "\",\n"
                            + "\"backend_roles\": "
                            + backendRolesString
                            + ",\n"
                            + "\"attributes\": {\n"
                            + "}} "
                    ),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, "Kibana"))
            );
    }

    public Response deleteUser(String user) throws IOException {
        return TestHelper
            .makeRequest(
                client(),
                "DELETE",
                "/_opendistro/_security/api/internalusers/" + user,
                null,
                "",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, "Kibana"))
            );
    }

    public Response createRoleMapping(String role, List<String> users) throws IOException {
        JsonArray usersString = new JsonArray();
        for (int i = 0; i < users.size(); i++) {
            usersString.add(users.get(i));
        }
        return TestHelper
            .makeRequest(
                client(),
                "PUT",
                "/_opendistro/_security/api/rolesmapping/" + role,
                null,
                TestHelper
                    .toHttpEntity(
                        "{\n" + "  \"backend_roles\" : [  ],\n" + "  \"hosts\" : [  ],\n" + "  \"users\" : " + usersString + "\n" + "}"
                    ),
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, "Kibana"))
            );
    }

    public void trainAndPredict(
        RestClient client,
        FunctionName functionName,
        String indexName,
        MLAlgoParams params,
        SearchSourceBuilder searchSourceBuilder,
        Consumer<Map<String, Object>> function
    ) throws IOException {
        MLInputDataset inputData = SearchQueryInputDataset
            .builder()
            .indices(ImmutableList.of(indexName))
            .searchSourceBuilder(searchSourceBuilder)
            .build();
        MLInput kmeansInput = MLInput.builder().algorithm(functionName).parameters(params).inputDataset(inputData).build();
        Response response = TestHelper
            .makeRequest(
                client,
                "POST",
                "/_plugins/_ml/_train_predict/" + functionName.name().toLowerCase(Locale.ROOT),
                ImmutableMap.of(),
                TestHelper.toHttpEntity(kmeansInput),
                null
            );
        Map map = parseResponseToMap(response);
        Map<String, Object> predictionResult = (Map<String, Object>) map.get("prediction_result");
        if (function != null) {
            function.accept(predictionResult);
        }
    }

    public void train(
        RestClient client,
        FunctionName functionName,
        String indexName,
        MLAlgoParams params,
        SearchSourceBuilder searchSourceBuilder,
        Consumer<Map<String, Object>> function,
        boolean async
    ) throws IOException {
        MLInputDataset inputData = SearchQueryInputDataset
            .builder()
            .indices(ImmutableList.of(indexName))
            .searchSourceBuilder(searchSourceBuilder)
            .build();
        MLInput kmeansInput = MLInput.builder().algorithm(functionName).parameters(params).inputDataset(inputData).build();
        String endpoint = "/_plugins/_ml/_train/" + functionName.name().toLowerCase(Locale.ROOT);
        if (async) {
            endpoint += "?async=true";
        }
        Response response = TestHelper.makeRequest(client, "POST", endpoint, ImmutableMap.of(), TestHelper.toHttpEntity(kmeansInput), null);
        verifyResponse(function, response);
    }

    public void predict(
        RestClient client,
        FunctionName functionName,
        String modelId,
        String indexName,
        MLAlgoParams params,
        SearchSourceBuilder searchSourceBuilder,
        Consumer<Map<String, Object>> function
    ) throws IOException {
        MLInputDataset inputData = SearchQueryInputDataset
            .builder()
            .indices(ImmutableList.of(indexName))
            .searchSourceBuilder(searchSourceBuilder)
            .build();
        MLInput kmeansInput = MLInput.builder().algorithm(functionName).parameters(params).inputDataset(inputData).build();
        String endpoint = "/_plugins/_ml/_predict/" + functionName.name().toLowerCase(Locale.ROOT) + "/" + modelId;
        Response response = TestHelper.makeRequest(client, "POST", endpoint, ImmutableMap.of(), TestHelper.toHttpEntity(kmeansInput), null);
        verifyResponse(function, response);
    }

    public void getModel(RestClient client, String modelId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/models/" + modelId, null, "", null);
        verifyResponse(function, response);
    }

    public void getTask(RestClient client, String taskId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/tasks/" + taskId, null, "", null);
        verifyResponse(function, response);
    }

    public void deleteModel(RestClient client, String modelId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "DELETE", "/_plugins/_ml/models/" + modelId, null, "", null);
        verifyResponse(function, response);
    }

    public void deleteTask(RestClient client, String taskId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "DELETE", "/_plugins/_ml/tasks/" + taskId, null, "", null);
        verifyResponse(function, response);
    }

    public void searchModelsWithAlgoName(RestClient client, String algoName, Consumer<Map<String, Object>> function) throws IOException {
        String query = String.format(Locale.ROOT, "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"algorithm\":\"%s\"}}]}}}", algoName);
        searchModels(client, query, function);
    }

    public void searchModels(RestClient client, String query, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/models/_search", null, query, null);
        verifyResponse(function, response);
    }

    public void searchTasksWithAlgoName(RestClient client, String algoName, Consumer<Map<String, Object>> function) throws IOException {
        String query = String.format(Locale.ROOT, "{\"query\":{\"bool\":{\"filter\":[{\"term\":{\"function_name\":\"%s\"}}]}}}", algoName);
        searchTasks(client, query, function);
    }

    public void searchTasks(RestClient client, String query, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/tasks/_search", null, query, null);
        verifyResponse(function, response);
    }

    private void verifyResponse(Consumer<Map<String, Object>> verificationConsumer, Response response) throws IOException {
        Map<String, Object> map = parseResponseToMap(response);
        if (verificationConsumer != null) {
            verificationConsumer.accept(map);
        }
    }

    public MLRegisterModelInput createRegisterModelInput(String modelGroupID) {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(768)
            .build();
        return MLRegisterModelInput
            .builder()
            .modelName("test_model_name")
            .version("1.0.0")
            .modelGroupId(modelGroupID)
            .functionName(FunctionName.TEXT_EMBEDDING)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .url(SENTENCE_TRANSFORMER_MODEL_URL)
            .deployModel(false)
            .hashValue("e13b74006290a9d0f58c1376f9629d4ebc05a0f9385f40db837452b167ae9021")
            .build();
    }

    public MLRegisterModelGroupInput createRegisterModelGroupInput(
        String name,
        List<String> backendRoles,
        AccessMode modelAccessMode,
        Boolean isAddAllBackendRoles
    ) {
        return MLRegisterModelGroupInput
            .builder()
            .name(name)
            .description("This is a test model group")
            .backendRoles(backendRoles)
            .modelAccessMode(modelAccessMode)
            .isAddAllBackendRoles(isAddAllBackendRoles)
            .build();
    }

    public MLUpdateModelGroupInput createUpdateModelGroupInput(
        String modelGroupId,
        String name,
        String description,
        List<String> backendRoles,
        AccessMode modelAccessMode,
        Boolean isAddAllBackendRoles
    ) {
        return MLUpdateModelGroupInput
            .builder()
            .modelGroupID(modelGroupId)
            .name(name)
            .description(description)
            .backendRoles(backendRoles)
            .modelAccessMode(modelAccessMode)
            .isAddAllBackendRoles(isAddAllBackendRoles)
            .build();
    }

    public void registerModelGroup(RestClient client, String input, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "POST", "/_plugins/_ml/model_groups/_register", null, input, null);
        verifyResponse(function, response);
    }

    public void updateModelGroup(RestClient client, String modelGroupId, String input, Consumer<Map<String, Object>> function)
        throws IOException {
        Response response = TestHelper.makeRequest(client, "PUT", "/_plugins/_ml/model_groups/" + modelGroupId, null, input, null);
        verifyResponse(function, response);
    }

    public void deleteModelGroup(RestClient client, String modelGroupId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "DELETE", "/_plugins/_ml/model_groups/" + modelGroupId, null, "", null);
        verifyResponse(function, response);
    }

    public void getModelGroup(RestClient client, String modelIGroupd, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/model_groups/" + modelIGroupd, null, "", null);
        verifyResponse(function, response);
    }

    public void searchModelGroups(RestClient client, String query, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/model_groups/_search", null, query, null);
        verifyResponse(function, response);
    }

    public void registerModel(RestClient client, String input, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "POST", "/_plugins/_ml/models/_register", null, input, null);
        verifyResponse(function, response);
    }

    public String registerModel(String input) throws IOException {
        Response response = TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/models/_register", null, input, null);
        return parseTaskIdFromResponse(response);
    }

    public void registerMLAgent(RestClient client, String input, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "POST", "/_plugins/_ml/agents/_register", null, input, null);
        verifyResponse(function, response);
    }

    public void executeAgent(RestClient client, String agentId, String input, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "POST", "/_plugins/_ml/agents/" + agentId + "/_execute", null, input, null);
        verifyResponse(function, response);
    }

    public void getAgent(RestClient client, String agentId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "GET", "/_plugins/_ml/agents/" + agentId, null, "", null);
        verifyResponse(function, response);
    }

    public void searchAgent(RestClient client, String input, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "POST", "/_plugins/_ml/agents/_search", null, input, null);
        verifyResponse(function, response);
    }

    public void deleteAgent(RestClient client, String agentId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper.makeRequest(client, "DELETE", "/_plugins/_ml/agents/" + agentId, null, "", null);
        verifyResponse(function, response);
    }

    public MLAgent createListIndexToolMLAgent() {
        MLToolSpec listIndexTool = MLToolSpec
            .builder()
            .type("ListIndexTool")
            .name("DemoListIndexTool")
            .parameters(Map.of("input", "${parameters.question}"))
            .build();
        return MLAgent
            .builder()
            .name("Test_Agent_For_CatIndex_tool")
            .type("flow")
            .description("this is a test agent for the ListIndexTool")
            .tools(List.of(listIndexTool))
            .build();
    }

    public void deployModel(RestClient client, MLRegisterModelInput registerModelInput, Consumer<Map<String, Object>> function)
        throws IOException,
        InterruptedException {
        String taskId = registerModel(TestHelper.toJsonString(registerModelInput));
        waitForTask(taskId, MLTaskState.COMPLETED);
        getTask(client(), taskId, response -> {
            String algorithm = (String) response.get(FUNCTION_NAME_FIELD);
            assertEquals(registerModelInput.getFunctionName().name(), algorithm);
            assertNotNull(response.get(MODEL_ID_FIELD));
            assertEquals(MLTaskState.COMPLETED.name(), response.get(STATE_FIELD));
            String modelId = (String) response.get(MODEL_ID_FIELD);
            try {
                // deploy model
                deployModel(client, modelId, function);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    public void deployModel(RestClient client, String modelId, Consumer<Map<String, Object>> function) throws IOException {
        Response response = TestHelper
            .makeRequest(client, "POST", "/_plugins/_ml/models/" + modelId + "/_deploy", null, (String) null, null);
        verifyResponse(function, response);
    }

    public String deployModel(String modelId) throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/models/" + modelId + "/_deploy", null, (String) null, null);
        return parseTaskIdFromResponse(response);
    }

    private String parseTaskIdFromResponse(Response response) throws IOException {
        Map map = parseResponseToMap(response);
        String taskId = (String) map.get(TASK_ID_FIELD);
        return taskId;
    }

    public static Map parseResponseToMap(Response response) throws IOException {
        HttpEntity entity = response.getEntity();
        assertNotNull(response);
        String entityString = TestHelper.httpEntityToString(entity);
        return StringUtils.gson.fromJson(entityString, Map.class);
    }

    /**
     * Polls _cluster/settings until the given setting key has the expected value in persistent settings.
     * Replaces arbitrary Thread.sleep() with active verification of setting propagation.
     */
    @SuppressWarnings("unchecked")
    protected static void waitForClusterSettingPropagation(String settingKey, String expectedValue, int timeoutSeconds) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            Response response = TestHelper.makeRequest(client(), "GET", "_cluster/settings?flat_settings=true", null, "", null);
            Map<String, Object> settings = parseResponseToMap(response);
            Map<String, Object> persistent = (Map<String, Object>) settings.get("persistent");
            if (persistent != null && expectedValue.equals(String.valueOf(persistent.get(settingKey)))) {
                return;
            }
            Thread.sleep(500);
        }
        fail("Cluster setting '" + settingKey + "' did not reach value '" + expectedValue + "' within " + timeoutSeconds + " seconds");
    }

    public Map getModelProfile(String modelId, Consumer verifyFunction) throws IOException {
        Response response = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/profile/models/" + modelId, null, (String) null, null);
        Map profile = parseResponseToMap(response);
        if (profile == null || profile.get("nodes") == null) {
            return new HashMap();
        }
        Map<String, Object> nodeProfiles = (Map) profile.get("nodes");
        for (Map.Entry<String, Object> entry : nodeProfiles.entrySet()) {
            Map<String, Object> modelProfiles = (Map) entry.getValue();
            assertNotNull(modelProfiles);
            for (Map.Entry<String, Object> modelProfileEntry : modelProfiles.entrySet()) {
                Map<String, Object> modelProfile = (Map) ((Map) modelProfileEntry.getValue()).get(modelId);
                if (verifyFunction != null) {
                    verifyFunction.accept(modelProfile);
                }
            }
        }
        return profile;
    }

    public MLInput createPredictTextEmbeddingInput() {
        TextDocsInputDataSet textDocsInputDataSet = TextDocsInputDataSet
            .builder()
            .docs(Arrays.asList("today is sunny", "this is a happy dog"))
            .build();
        return MLInput.builder().inputDataset(textDocsInputDataSet).algorithm(FunctionName.TEXT_EMBEDDING).build();
    }

    public Map predictTextEmbedding(String modelId) throws IOException {
        MLInput input = createPredictTextEmbeddingInput();
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/models/" + modelId + "/_predict", null, TestHelper.toJsonString(input), null);
        Map result = parseResponseToMap(response);
        List<Object> embeddings = (List) result.get("inference_results");
        assertEquals(2, embeddings.size());
        for (Object embedding : embeddings) {
            Map<String, Object> embeddingMap = (Map) embedding;
            List<Object> tensors = (List) embeddingMap.get("output");
            assertEquals(1, tensors.size());
            Map<String, Object> tensorMap = (Map) tensors.get(0);
            assertEquals(4, tensorMap.size());
            assertEquals("sentence_embedding", tensorMap.get("name"));
            assertEquals("FLOAT32", tensorMap.get("data_type"));
            List shape = (List) tensorMap.get("shape");
            assertEquals(1, shape.size());
            assertEquals(768, ((Double) shape.get(0)).longValue());
            List data = (List) tensorMap.get("data");
            assertEquals(768, data.size());
        }
        return result;
    }

    public Map predictTextEmbeddingModel(String modelId, MLInput input) throws IOException {
        String requestBody = TestHelper.toJsonString(input);
        Response response = null;
        try {
            response = TestHelper
                .makeRequest(client(), "POST", "/_plugins/_ml/_predict/TEXT_EMBEDDING/" + modelId, null, requestBody, null);
        } catch (ResponseException e) {
            log.error(e.getMessage(), e);
            response = e.getResponse();
        }
        return parseResponseToMap(response);
    }

    public Consumer<Map<String, Object>> verifyTextEmbeddingModelDeployed() {
        return (modelProfile) -> {
            if (modelProfile.containsKey("model_state")) {
                assertEquals(MLModelState.DEPLOYED.name(), modelProfile.get("model_state"));
                assertTrue(((String) modelProfile.get("predictor")).startsWith("org.opensearch.ml.engine.algorithms.TextEmbeddingModel@"));
            }
            List<String> workNodes = (List) modelProfile.get("worker_nodes");
            assertTrue(workNodes.size() > 0);
        };
    }

    public Consumer<Map<String, Object>> verifyRemoteModelDeployed() {
        return (modelProfile) -> {
            if (modelProfile.containsKey("model_state")) {
                assertEquals(MLModelState.DEPLOYED.name(), modelProfile.get("model_state"));
                assertTrue(((String) modelProfile.get("predictor")).startsWith("org.opensearch.ml.engine.algorithms.remote.RemoteModel@"));
            }
            List<String> workNodes = (List) modelProfile.get("worker_nodes");
            assertTrue(workNodes.size() > 0);
        };
    }

    public Map undeployModel(String modelId) throws IOException {
        Response response = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/models/" + modelId + "/_undeploy", null, (String) null, null);
        return parseResponseToMap(response);
    }

    public String getTaskState(String taskId) throws IOException {
        Response response = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/tasks/" + taskId, null, "", null);
        Map<String, Object> task = parseResponseToMap(response);
        return (String) task.get("state");
    }

    public void waitForTask(String taskId, MLTaskState targetState) throws InterruptedException {
        AtomicBoolean taskDone = new AtomicBoolean(false);
        AtomicReference<String> lastState = new AtomicReference<>();
        waitUntil(() -> {
            try {
                String state = getTaskState(taskId);
                lastState.set(state);
                if (targetState.name().equals(state)) {
                    taskDone.set(true);
                } else if (MLTaskState.FAILED.name().equals(state) || MLTaskState.CANCELLED.name().equals(state)) {
                    // Task reached a terminal failure state — stop waiting immediately
                    taskDone.set(true);
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            return taskDone.get();
        }, CUSTOM_MODEL_TIMEOUT, TimeUnit.MILLISECONDS);
        assertTrue(
            String
                .format(
                    Locale.ROOT,
                    "Task Id %s could not get to %s state within %d ms, last state: %s",
                    taskId,
                    targetState.name(),
                    CUSTOM_MODEL_TIMEOUT,
                    lastState.get()
                ),
            taskDone.get()
        );
    }

    public String registerConnector(String createConnectorInput) throws IOException, InterruptedException {
        Response response;
        try {
            response = RestMLRemoteInferenceIT.createConnector(createConnectorInput);
        } catch (Throwable throwable) {
            // Add retry for `The ML encryption master key has not been initialized yet. Please retry after waiting for 10 seconds.`
            TimeUnit.SECONDS.sleep(10);
            response = RestMLRemoteInferenceIT.createConnector(createConnectorInput);
        }
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        return connectorId;

    }

    public String registerRemoteModel(String createConnectorInput, String modelName, boolean deploy) throws IOException,
        InterruptedException {
        Response response = RestMLRemoteInferenceIT.createConnector(createConnectorInput);
        Map responseMap = parseResponseToMap(response);
        String connectorId = (String) responseMap.get("connector_id");
        response = RestMLRemoteInferenceIT.registerRemoteModel(modelName, modelName, connectorId);
        responseMap = parseResponseToMap(response);
        String modelId = (String) responseMap.get("model_id");
        if (deploy) {
            response = RestMLRemoteInferenceIT.deployRemoteModel(modelId);
            responseMap = parseResponseToMap(response);
            String taskId = (String) responseMap.get("task_id");
            waitForTask(taskId, MLTaskState.COMPLETED);
        }
        return modelId;
    }

    public Map searchWithPipeline(RestClient client, String indexName, String pipelineName, String query) throws IOException {
        String formattedQuery = String.format(Locale.ROOT, query);
        Response response = TestHelper
            .makeRequest(client, "GET", "/" + indexName + "/" + "_search?search_pipeline=" + pipelineName, null, formattedQuery, null);
        return parseResponseToMap(response);
    }

    /**
     * Checks whether a remote hostname is reachable via DNS resolution.
     * Use this to skip tests that require external services when the CI
     * environment has no network access to that host.
     *
     * @param hostname the hostname to check (e.g. "api.openai.com")
     * @return true if the hostname resolves successfully, false otherwise
     */
    public static boolean isServiceReachable(String hostname) {
        try {
            java.net.InetAddress.getByName(hostname);
            return true;
        } catch (java.net.UnknownHostException e) {
            return false;
        }
    }
}
