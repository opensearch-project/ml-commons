/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.net.ssl.SSLContext;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.opensearch.ml.common.agent.MLToolSpec;
import org.opensearch.ml.common.connector.CertificateProcessor;
import org.opensearch.ml.common.connector.ConnectorClientConfig;
import org.opensearch.ml.common.connector.McpStreamableHttpConnector;
import org.opensearch.ml.common.exception.MLException;
import org.opensearch.ml.common.exception.MLValidationException;
import org.opensearch.ml.common.httpclient.ConnectorAddressValidator;
import org.opensearch.ml.common.httpclient.MLSslContextFactory;
import org.opensearch.ml.engine.MLStaticMockBase;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import tools.jackson.databind.json.JsonMapper;

public class McpStreamableHttpConnectorExecutorTest extends MLStaticMockBase {

    @Mock
    private McpStreamableHttpConnector mockConnector;
    @Mock
    private McpSyncClient mcpClient;
    @Mock
    private McpClient.SyncSpec builder;

    private Supplier<ConnectorAddressValidator> originalValidatorSupplier;

    @Before
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        originalValidatorSupplier = McpServerAddressPolicy.validatorSupplier();
        McpServerAddressPolicy.setValidatorSupplier(() -> ConnectorAddressValidator.DEFAULT);
        Map<String, String> decryptedHeaders = Map.of("Authorization", "Bearer secret-token");

        when(mockConnector.getUrl()).thenReturn(McpServerAddressPolicyTest.PUBLIC_IP_URL);
        when(mockConnector.getDecryptedHeaders()).thenReturn(decryptedHeaders);

        /* ---------- stub the fluent builder chain ------------------------ */
        when(builder.requestTimeout(any())).thenReturn(builder);
        when(builder.capabilities(any())).thenReturn(builder);
        when(builder.jsonSchemaValidator(any())).thenReturn(builder);
        when(builder.build()).thenReturn(mcpClient);
    }

    @After
    public void restoreValidatorSupplier() {
        McpServerAddressPolicy.setValidatorSupplier(originalValidatorSupplier);
    }

    @Test
    public void getMcpToolSpecs_returnsExpectedSpecs() {

        String inputSchemaJSON =
            "{\"type\":\"object\",\"properties\":{\"state\":{\"title\":\"State\",\"type\":\"string\"}},\"required\":[\"state\"],\"additionalProperties\":false}";

        McpSchema.Tool tool = McpSchema.Tool
            .builder()
            .name("tool1")
            .description("desc1")
            .inputSchema(new JacksonMcpJsonMapper(JsonMapper.shared()), inputSchemaJSON)
            .build();
        McpSchema.ListToolsResult mockTools = new McpSchema.ListToolsResult(List.of(tool), null);

        when(mcpClient.listTools()).thenReturn(mockTools);
        when(mcpClient.initialize()).thenReturn(null);

        try (MockedStatic<McpClient> mocked = mockStatic(McpClient.class)) {
            mocked.when(() -> McpClient.sync(any(McpClientTransport.class))).thenReturn(builder);
            McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);
            List<MLToolSpec> specs = exec.getMcpToolSpecs();

            Assert.assertEquals(1, specs.size());
            MLToolSpec spec = specs.get(0);
            Assert.assertEquals("tool1", spec.getName());
            Assert.assertEquals("desc1", spec.getDescription());
            Assert.assertEquals(inputSchemaJSON, spec.getAttributes().get("input_schema"));
            Assert.assertSame(mcpClient, spec.getRuntimeResources().get("mcp_sync_client"));
            mocked.verify(() -> McpClient.sync(any(McpClientTransport.class)));
            verify(builder, times(1)).build();
            verify(mcpClient, times(1)).initialize();
            verify(mcpClient, times(1)).listTools();
        }
    }

    @Test
    public void getMcpToolSpecs_throwsOnInitError() {

        when(mcpClient.initialize()).thenThrow(new RuntimeException("Error initializing"));
        try (MockedStatic<McpClient> mocked = mockStatic(McpClient.class)) {
            mocked.when(() -> McpClient.sync(any(McpClientTransport.class))).thenReturn(builder);
            McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);

            assertThrows(RuntimeException.class, () -> exec.getMcpToolSpecs());
        }
    }

    @Test
    public void getMcpToolSpecs_throwsOnListToolsError() {

        when(mcpClient.initialize()).thenReturn(null);
        when(mcpClient.listTools()).thenThrow(new RuntimeException("Error listing tools"));
        try (MockedStatic<McpClient> mocked = mockStatic(McpClient.class)) {
            mocked.when(() -> McpClient.sync(any(McpClientTransport.class))).thenReturn(builder);
            McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);

            assertThrows(RuntimeException.class, () -> exec.getMcpToolSpecs());
        }
    }

    @Test
    public void testUnimplementedMethods_ThrowUnsupportedOperationException() {
        McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);

        assertThrows(UnsupportedOperationException.class, () -> exec.invokeRemoteService(null, null, null, null, null, null));
        assertThrows(UnsupportedOperationException.class, () -> exec.getScriptService());
        assertThrows(UnsupportedOperationException.class, () -> exec.getRateLimiter());
        assertThrows(UnsupportedOperationException.class, () -> exec.getMlGuard());
        assertThrows(UnsupportedOperationException.class, () -> exec.getUserRateLimiterMap());

    }

    /** Config the executor handed to MLSslContextFactory, captured for assertions. */
    private ConnectorClientConfig capturedConfig;
    /** Endpoint the executor handed to the transport builder. */
    private String capturedEndpoint;

    /**
     * Drives getMcpToolSpecs with MLSslContextFactory stubbed, applies the captured customizeClient
     * consumer to a mock HttpClient.Builder, and returns that builder.
     *
     * <p>Stubbing the factory keeps these tests about wiring: the exact instance the factory returns
     * must be the one installed on the client. What the factory produces for a given config is
     * covered by MLSslContextFactoryTest and MLSslContextFactoryTlsHandshakeTest.
     */
    private HttpClient.Builder captureClientCustomization(SSLContext factoryResult) {
        HttpClient.Builder clientBuilder = mock(HttpClient.Builder.class);
        HttpClientStreamableHttpTransport.Builder transportBuilder = mock(HttpClientStreamableHttpTransport.Builder.class);

        when(transportBuilder.jsonMapper(any())).thenReturn(transportBuilder);
        when(transportBuilder.endpoint(anyString())).thenReturn(transportBuilder);
        when(transportBuilder.connectTimeout(any())).thenReturn(transportBuilder);
        when(transportBuilder.customizeClient(any())).thenReturn(transportBuilder);
        when(transportBuilder.customizeRequest(any())).thenReturn(transportBuilder);
        when(transportBuilder.httpRequestCustomizer(any())).thenReturn(transportBuilder);
        when(transportBuilder.build()).thenReturn(mock(HttpClientStreamableHttpTransport.class));

        when(mcpClient.initialize()).thenReturn(null);
        when(mcpClient.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(), null));

        ArgumentCaptor<ConnectorClientConfig> configCaptor = ArgumentCaptor.forClass(ConnectorClientConfig.class);

        try (
            MockedStatic<MLSslContextFactory> mockedFactory = mockStatic(MLSslContextFactory.class);
            MockedStatic<HttpClientStreamableHttpTransport> mockedTransport = mockStatic(HttpClientStreamableHttpTransport.class);
            MockedStatic<McpClient> mockedClient = mockStatic(McpClient.class)
        ) {
            mockedFactory.when(() -> MLSslContextFactory.create(any(), any(), any())).thenReturn(factoryResult);
            mockedTransport.when(() -> HttpClientStreamableHttpTransport.builder(anyString())).thenReturn(transportBuilder);
            mockedClient.when(() -> McpClient.sync(any(McpClientTransport.class))).thenReturn(builder);

            new McpStreamableHttpConnectorExecutor(mockConnector).getMcpToolSpecs();

            mockedFactory.verify(() -> MLSslContextFactory.create(configCaptor.capture(), any(), any()));
        }
        capturedConfig = configCaptor.getValue();

        // The SDK overwrites connectTimeout in build(), so it must be set on the transport builder.
        verify(transportBuilder).connectTimeout(Duration.ofSeconds(30));
        ArgumentCaptor<String> endpointCaptor = ArgumentCaptor.forClass(String.class);
        verify(transportBuilder).endpoint(endpointCaptor.capture());
        capturedEndpoint = endpointCaptor.getValue();
        // Every request is checked against the connector address settings.
        verify(transportBuilder).httpRequestCustomizer(any());

        ArgumentCaptor<Consumer<HttpClient.Builder>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(transportBuilder).customizeClient(captor.capture());
        captor.getValue().accept(clientBuilder);

        // Asserted only after accept(), otherwise the mock has no interactions and this cannot fail.
        verify(clientBuilder, never()).connectTimeout(any());
        return clientBuilder;
    }

    @Test
    public void getMcpToolSpecs_defaultConfig_doesNotOverrideSslContext() {
        HttpClient.Builder clientBuilder = captureClientCustomization(null);

        verify(clientBuilder).followRedirects(HttpClient.Redirect.NEVER);
        verify(clientBuilder, never()).sslContext(any());
        Assert.assertNotEquals(Boolean.TRUE, capturedConfig.getMutualTlsEnabled());
        Assert.assertNotEquals(Boolean.TRUE, capturedConfig.getSkipSslVerification());
    }

    @Test
    public void getMcpToolSpecs_noEndpointParameter_usesSdkDefaultPath() {
        // "/mcp", not "/mcp/": servers that serve /mcp answer /mcp/ with a redirect, which is not followed.
        captureClientCustomization(null);
        Assert.assertEquals("/mcp", capturedEndpoint);
    }

    @Test
    public void getMcpToolSpecs_endpointParameter_usedAsGiven() {
        when(mockConnector.getParameters()).thenReturn(Map.of("endpoint", "/_plugins/_ml/mcp/"));
        captureClientCustomization(null);
        Assert.assertEquals("/_plugins/_ml/mcp/", capturedEndpoint);
    }

    /** Failure from the last {@link #endpointsTried} call, or null. */
    private Exception endpointsTriedFailure;

    /**
     * Runs getMcpToolSpecs with the transport builder mocked, handing out {@code clients} in order, and returns the
     * endpoints the executor built a transport for.
     */
    private List<String> endpointsTried(McpSyncClient first, McpSyncClient... rest) {
        HttpClientStreamableHttpTransport.Builder transportBuilder = mock(HttpClientStreamableHttpTransport.Builder.class);
        when(transportBuilder.jsonMapper(any())).thenReturn(transportBuilder);
        when(transportBuilder.endpoint(anyString())).thenReturn(transportBuilder);
        when(transportBuilder.connectTimeout(any())).thenReturn(transportBuilder);
        when(transportBuilder.customizeClient(any())).thenReturn(transportBuilder);
        when(transportBuilder.customizeRequest(any())).thenReturn(transportBuilder);
        when(transportBuilder.httpRequestCustomizer(any())).thenReturn(transportBuilder);
        when(transportBuilder.build()).thenReturn(mock(HttpClientStreamableHttpTransport.class));
        when(builder.build()).thenReturn(first, rest);
        endpointsTriedFailure = null;
        try (
            MockedStatic<HttpClientStreamableHttpTransport> mockedTransport = mockStatic(HttpClientStreamableHttpTransport.class);
            MockedStatic<McpClient> mockedClient = mockStatic(McpClient.class)
        ) {
            mockedTransport.when(() -> HttpClientStreamableHttpTransport.builder(anyString())).thenReturn(transportBuilder);
            mockedClient.when(() -> McpClient.sync(any(McpClientTransport.class))).thenReturn(builder);
            new McpStreamableHttpConnectorExecutor(mockConnector).getMcpToolSpecs();
        } catch (Exception e) {
            endpointsTriedFailure = e;
        }
        ArgumentCaptor<String> endpoints = ArgumentCaptor.forClass(String.class);
        verify(transportBuilder, Mockito.atLeastOnce()).endpoint(endpoints.capture());
        return endpoints.getAllValues();
    }

    private static McpSyncClient failingClient(RuntimeException failure) {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.initialize()).thenThrow(failure);
        return client;
    }

    private static McpSyncClient workingClient() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.initialize()).thenReturn(null);
        when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(), null));
        return client;
    }

    /** What the SDK throws when the server answers with a status it does not handle, such as a 307. */
    private static RuntimeException statusFailure() {
        return new RuntimeException("Client failed to initialize", new RuntimeException("Failed to send message: response 307"));
    }

    @Test
    public void getMcpToolSpecs_noEndpointParameter_defaultRefused_triesLegacyPathOnce() {
        McpSyncClient failing = failingClient(statusFailure());
        McpSyncClient working = workingClient();

        Assert.assertEquals(List.of("/mcp", "/mcp/"), endpointsTried(failing, working));
        Assert.assertNull(endpointsTriedFailure);
        verify(failing).close();
        verify(working, never()).close();
        verify(working).listTools();
    }

    @Test
    public void getMcpToolSpecs_noEndpointParameter_bothPathsRefused_failsWithBothCauses() {
        RuntimeException first = statusFailure();
        McpSyncClient failing = failingClient(first);
        McpSyncClient failingAgain = failingClient(new RuntimeException("Failed to send message: response 404"));

        Assert.assertEquals(List.of("/mcp", "/mcp/"), endpointsTried(failing, failingAgain));
        Assert.assertTrue(endpointsTriedFailure instanceof MLException);
        Throwable both = endpointsTriedFailure.getCause();
        Assert
            .assertEquals(
                "MCP server accepted neither /mcp (Failed to send message: response 307) nor /mcp/ (Failed to send message: response 404);"
                    + " set the connector's endpoint parameter to the path the server serves",
                both.getMessage()
            );
        Assert.assertSame(first, both.getCause());
        Assert.assertEquals("Failed to send message: response 404", both.getSuppressed()[0].getMessage());
        verify(failingAgain).close();
    }

    @Test
    public void getMcpToolSpecs_noEndpointParameter_sameFailureTwice_reportedOnce() {
        // A client that throws the same instance on each attempt must not trip self-suppression.
        RuntimeException failure = statusFailure();
        Assert.assertEquals(List.of("/mcp", "/mcp/"), endpointsTried(failingClient(failure), failingClient(failure)));
        Assert.assertTrue(endpointsTriedFailure instanceof MLException);
        Assert.assertSame(failure, endpointsTriedFailure.getCause().getCause());
    }

    @Test
    public void getMcpToolSpecs_endpointParameterSet_noFallback() {
        when(mockConnector.getParameters()).thenReturn(Map.of("endpoint", "/mcp"));
        Assert.assertEquals(List.of("/mcp"), endpointsTried(failingClient(statusFailure()), workingClient()));
        Assert.assertTrue(endpointsTriedFailure instanceof MLException);
    }

    @Test
    public void getMcpToolSpecs_noEndpointParameter_serverUnreachable_noFallback() {
        for (RuntimeException unreachable : List
            .of(
                new RuntimeException(new java.net.ConnectException("Connection refused")),
                new RuntimeException(new java.net.http.HttpConnectTimeoutException("timed out")),
                new RuntimeException(new java.util.concurrent.TimeoutException("Did not observe any item")),
                new RuntimeException(new IllegalArgumentException("MCP request is not addressed to the connector's MCP server")),
                new RuntimeException(new javax.net.ssl.SSLHandshakeException("PKIX path building failed")),
                new RuntimeException(new McpHttpClientTransportAuthorizationException("Authorization error when sending message", null))
            )) {
            Assert
                .assertEquals(
                    String.valueOf(unreachable.getCause()),
                    List.of("/mcp"),
                    endpointsTried(failingClient(unreachable), workingClient())
                );
            Assert.assertTrue(endpointsTriedFailure instanceof MLException);
        }
    }

    @Test
    public void serverResponded_classifiesFailures() {
        Assert.assertTrue(McpStreamableHttpConnectorExecutor.serverResponded(statusFailure()));
        Assert
            .assertFalse(
                McpStreamableHttpConnectorExecutor
                    .serverResponded(new RuntimeException(new RuntimeException(new java.net.ConnectException())))
            );
        Assert.assertFalse(McpStreamableHttpConnectorExecutor.serverResponded(new IllegalArgumentException("refused")));
    }

    @Test
    public void getMcpToolSpecs_skipSslVerification_installsSslContext() throws Exception {
        when(mockConnector.getConnectorClientConfig())
            .thenReturn(ConnectorClientConfig.builder().connectionTimeout(30).readTimeout(30).skipSslVerification(true).build());
        SSLContext expected = SSLContext.getInstance("TLS");
        expected.init(null, null, null);

        HttpClient.Builder clientBuilder = captureClientCustomization(expected);

        // The exact instance the factory produced must be the one installed.
        verify(clientBuilder).sslContext(same(expected));
        verify(clientBuilder).followRedirects(HttpClient.Redirect.NEVER);
        Assert.assertEquals(Boolean.TRUE, capturedConfig.getSkipSslVerification());
    }

    @Test
    public void getMcpToolSpecs_validMutualTlsConfig_installsSslContext() throws Exception {
        Map<String, String> credentials = new HashMap<>();
        credentials.put(CertificateProcessor.CLIENT_CERT_PEM_FIELD, readFixture("mtls-client-cert.pem"));
        credentials.put(CertificateProcessor.CLIENT_KEY_PEM_FIELD, readFixture("mtls-client-key.pem"));

        when(mockConnector.getDecryptedCredential()).thenReturn(credentials);
        when(mockConnector.getConnectorClientConfig())
            .thenReturn(
                ConnectorClientConfig.builder().connectionTimeout(30).readTimeout(30).mutualTlsEnabled(true).keystoreType("PEM").build()
            );
        SSLContext expected = SSLContext.getInstance("TLS");
        expected.init(null, null, null);

        HttpClient.Builder clientBuilder = captureClientCustomization(expected);

        verify(clientBuilder).sslContext(same(expected));
        verify(clientBuilder).followRedirects(HttpClient.Redirect.NEVER);
        Assert.assertEquals(Boolean.TRUE, capturedConfig.getMutualTlsEnabled());
    }

    @Test
    public void getMcpToolSpecs_privateIpDisabled_refusesPrivateTargetsBeforeConnecting() throws Exception {
        for (String url : List
            .of("http://10.0.0.5:8080", "http://127.0.0.1:9200", "http://[::ffff:10.0.0.5]", "http://[::ffff:127.0.0.1]")) {
            assertRefusedBeforeConnecting(url, null);
        }
    }

    @Test
    public void getMcpToolSpecs_privateIpDisabled_refusesHostnameResolvingToPrivateAddress() throws Exception {
        assertRefusedBeforeConnecting("https://mcp.example.com", InetAddress.getByAddress("mcp.example.com", new byte[] { 10, 0, 0, 5 }));
        byte[] mapped = { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, (byte) 192, (byte) 168, 1, 10 };
        assertRefusedBeforeConnecting("https://mcp.example.com", Inet6Address.getByAddress("mcp.example.com", mapped, -1));
    }

    /** The executor throws the validator's refusal itself, and never builds an MCP client. */
    private void assertRefusedBeforeConnecting(String url, InetAddress resolved) {
        when(mockConnector.getUrl()).thenReturn(url);
        try (
            MockedStatic<McpClient> mockedClient = mockStatic(McpClient.class);
            MockedStatic<InetAddress> dns = resolved == null ? null : mockStatic(InetAddress.class)
        ) {
            if (dns != null) {
                McpServerAddressPolicyTest.stubDns(dns, resolved);
            }
            mockedClient.when(() -> McpClient.sync(any(McpClientTransport.class))).thenReturn(builder);
            McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);

            IllegalArgumentException e = assertThrows(url, IllegalArgumentException.class, exec::getMcpToolSpecs);
            Assert.assertTrue(url + ": " + e.getMessage(), e.getMessage().contains("private ip address"));
            mockedClient.verify(() -> McpClient.sync(any(McpClientTransport.class)), never());
        }
    }

    @Test
    public void getMcpToolSpecs_endpointParameterOnAnotherHost_refusedBeforeConnecting() {
        when(mockConnector.getParameters()).thenReturn(Map.of("endpoint", "//203.0.113.11/mcp"));
        try (MockedStatic<McpClient> mockedClient = mockStatic(McpClient.class)) {
            McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, exec::getMcpToolSpecs);
            Assert.assertTrue(e.getMessage(), e.getMessage().contains("not on the connector's MCP server"));
            mockedClient.verify(() -> McpClient.sync(any(McpClientTransport.class)), never());
        }
    }

    @Test
    public void getMcpToolSpecs_redirectFromMcpServer_failsWithoutFollowing() throws Exception {
        // Loopback servers, so private addresses are allowed here; the redirect is refused on its own.
        McpServerAddressPolicy.setValidatorSupplier(() -> new ConnectorAddressValidator(true, null, null));
        try (McpLoopbackServers servers = McpLoopbackServers.start(McpLoopbackServers.redirectToTarget())) {
            assertCallFailsWithoutReachingTarget(servers);
            // The real 307 counts as a response, so the older default path is tried; it is redirected too.
            Assert.assertTrue(servers.serverRequests.toString(), servers.serverRequests.contains("POST /mcp"));
            Assert.assertTrue(servers.serverRequests.toString(), servers.serverRequests.contains("POST /mcp/"));
        }
    }

    @Test
    public void getMcpToolSpecs_unauthorizedOnDefaultPath_noFallback() throws Exception {
        McpServerAddressPolicy.setValidatorSupplier(() -> new ConnectorAddressValidator(true, null, null));
        try (McpLoopbackServers servers = McpLoopbackServers.start((exchange, targetUrl) -> exchange.sendResponseHeaders(401, -1))) {
            assertCallFailsWithoutReachingTarget(servers);
            Assert.assertTrue(servers.serverRequests.toString(), servers.serverRequests.contains("POST /mcp"));
            Assert.assertFalse(servers.serverRequests.toString(), servers.serverRequests.contains("POST /mcp/"));
        }
    }

    @Test
    public void getMcpToolSpecs_nothingListening_failureIsNotAResponse() throws Exception {
        McpServerAddressPolicy.setValidatorSupplier(() -> new ConnectorAddressValidator(true, null, null));
        int closedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 1, InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }))) {
            closedPort = socket.getLocalPort();
        }
        when(mockConnector.getUrl()).thenReturn("http://127.0.0.1:" + closedPort);
        when(mockConnector.getConnectorClientConfig())
            .thenReturn(ConnectorClientConfig.builder().connectionTimeout(5).readTimeout(2).build());

        McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);
        MLException e = assertThrows(MLException.class, exec::getMcpToolSpecs);
        Assert.assertFalse(String.valueOf(e.getCause()), McpStreamableHttpConnectorExecutor.serverResponded(e.getCause()));
    }

    private void assertCallFailsWithoutReachingTarget(McpLoopbackServers servers) {
        when(mockConnector.getUrl()).thenReturn(servers.serverUrl());
        when(mockConnector.getConnectorClientConfig())
            .thenReturn(ConnectorClientConfig.builder().connectionTimeout(5).readTimeout(2).build());

        McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);
        assertThrows(RuntimeException.class, exec::getMcpToolSpecs);
        Assert.assertTrue("request never reached the MCP server", servers.serverHits.get() >= 1);
        Assert.assertEquals("request reached the target", 0, servers.targetHits.get());
    }

    private String readFixture(String filename) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/certificates/" + filename)) {
            Assert.assertNotNull("Missing test fixture on classpath: /certificates/" + filename, in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    public void getMcpToolSpecs_invalidMutualTlsConfig_throwsActionableValidationException() {
        when(mockConnector.getDecryptedCredential()).thenReturn(new HashMap<>());
        when(mockConnector.getConnectorClientConfig())
            .thenReturn(
                ConnectorClientConfig.builder().connectionTimeout(30).readTimeout(30).mutualTlsEnabled(true).keystoreType("PEM").build()
            );

        McpStreamableHttpConnectorExecutor exec = new McpStreamableHttpConnectorExecutor(mockConnector);

        MLValidationException exception = assertThrows(MLValidationException.class, exec::getMcpToolSpecs);
        Assert
            .assertFalse(
                "Validation detail must not be hidden behind the generic MCP error: " + exception.getMessage(),
                exception.getMessage().contains("Unexpected error while getting MCP tools")
            );
    }

}
