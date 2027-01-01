/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.opensearch.ml.common.CommonValue.ENDPOINT_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_DEFAULT_STREAMABLE_HTTP_ENDPOINT;
import static org.opensearch.ml.common.CommonValue.MCP_SYNC_CLIENT;
import static org.opensearch.ml.common.CommonValue.MCP_TOOLS_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_TOOL_DESCRIPTION_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_TOOL_INPUT_SCHEMA_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_TOOL_NAME_FIELD;
import static org.opensearch.ml.common.CommonValue.TOOL_INPUT_SCHEMA_FIELD;
import static org.opensearch.ml.common.connector.ConnectorProtocols.MCP_STREAMABLE_HTTP;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;

import org.apache.logging.log4j.Logger;
import org.opensearch.common.collect.Tuple;
import org.opensearch.common.util.TokenBucket;
import org.opensearch.core.action.ActionListener;
import org.opensearch.ml.common.agent.MLToolSpec;
import org.opensearch.ml.common.connector.CertificateProcessor;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.McpStreamableHttpConnector;
import org.opensearch.ml.common.exception.MLException;
import org.opensearch.ml.common.httpclient.MLSslContextFactory;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.model.MLGuard;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.ml.engine.algorithms.remote.streaming.StreamPredictActionListener;
import org.opensearch.ml.engine.annotation.ConnectorExecutor;
import org.opensearch.ml.engine.tools.McpStreamableHttpTool;
import org.opensearch.script.ScriptService;
import org.opensearch.transport.client.Client;

import com.google.gson.Gson;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.jackson3.JacksonJsonSchemaValidatorSupplier;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;

@Log4j2
@ConnectorExecutor(MCP_STREAMABLE_HTTP)
public class McpStreamableHttpConnectorExecutor extends AbstractConnectorExecutor {

    // Cached singletons; the suppliers' outputs are thread-safe and the schema validator caches compiled schemas.
    // Explicit instances also bypass the MCP SDK's ServiceLoader lookup, which fails under plugin classloader isolation.
    private static final McpJsonMapper JSON_MAPPER = new JacksonMcpJsonMapperSupplier().get();
    private static final JsonSchemaValidator JSON_SCHEMA_VALIDATOR = new JacksonJsonSchemaValidatorSupplier().get();

    @Getter
    private McpStreamableHttpConnector connector;
    @Getter
    @Setter
    private Client client;

    private final CertificateProcessor certificateProcessor = new CertificateProcessor();

    public McpStreamableHttpConnectorExecutor(Connector connector) {
        super.initialize(connector);
        this.connector = (McpStreamableHttpConnector) connector;
    }

    public List<MLToolSpec> getMcpToolSpecs() {
        String mcpServerUrl = connector.getUrl();
        String configuredEndpoint = Optional.ofNullable(connector.getParameters()).map(params -> params.get(ENDPOINT_FIELD)).orElse(null);
        String endpoint = configuredEndpoint != null ? configuredEndpoint : MCP_DEFAULT_STREAMABLE_HTTP_ENDPOINT;
        List<MLToolSpec> mcpToolSpecs = new ArrayList<>();

        SSLContext sslContext = MLSslContextFactory
            .create(super.getConnectorClientConfig(), connector.getDecryptedCredential(), certificateProcessor);
        // Outside the try below so a refused or unresolvable host reaches the caller as it is.
        URI mcpServerUri = McpServerAddressPolicy.validateServerUrl(mcpServerUrl);
        McpServerAddressPolicy.validateEndpoint(mcpServerUri, endpoint);

        try {
            McpSyncClient client;
            try {
                client = initializedClient(mcpServerUri, endpoint, sslContext);
            } catch (RuntimeException e) {
                if (configuredEndpoint != null || !serverResponded(e)) {
                    throw e;
                }
                // Servers built on older MCP SDKs serve /mcp/ and answer /mcp with a redirect, which is not followed.
                log
                    .info(
                        "MCP server {} did not accept {} ({}), trying {}; set the connector's endpoint parameter to the path the server serves",
                        mcpServerUri.getAuthority(),
                        MCP_DEFAULT_STREAMABLE_HTTP_ENDPOINT,
                        rootMessage(e),
                        LEGACY_DEFAULT_ENDPOINT
                    );
                try {
                    client = initializedClient(mcpServerUri, LEGACY_DEFAULT_ENDPOINT, sslContext);
                } catch (RuntimeException retryFailure) {
                    RuntimeException both = new RuntimeException(
                        "MCP server accepted neither "
                            + MCP_DEFAULT_STREAMABLE_HTTP_ENDPOINT
                            + " ("
                            + rootMessage(e)
                            + ") nor "
                            + LEGACY_DEFAULT_ENDPOINT
                            + " ("
                            + rootMessage(retryFailure)
                            + "); set the connector's endpoint parameter to the path the server serves",
                        e
                    );
                    both.addSuppressed(retryFailure);
                    throw both;
                }
            }
            McpSchema.ListToolsResult tools = client.listTools();

            // Process the results
            Gson gson = new Gson();
            String json = gson.toJson(tools, McpSchema.ListToolsResult.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = gson.fromJson(json, Map.class);

            @SuppressWarnings("unchecked")
            List<Object> mcpTools = (List<Object>) map.get(MCP_TOOLS_FIELD);

            for (Object tool : mcpTools) {
                @SuppressWarnings("unchecked")
                Map<String, Object> toolMap = (Map<String, Object>) tool;
                Map<String, String> attributes = new HashMap<>();
                attributes.put(TOOL_INPUT_SCHEMA_FIELD, StringUtils.toJson(toolMap.get(MCP_TOOL_INPUT_SCHEMA_FIELD)));

                String description = (toolMap.containsKey(MCP_TOOL_DESCRIPTION_FIELD))
                    ? StringUtils.processTextDoc(toolMap.get(MCP_TOOL_DESCRIPTION_FIELD).toString())
                    : McpStreamableHttpTool.DEFAULT_DESCRIPTION;
                MLToolSpec mlToolSpec = MLToolSpec
                    .builder()
                    .type(McpStreamableHttpTool.TYPE)
                    .name(toolMap.get(MCP_TOOL_NAME_FIELD).toString())
                    .description(description)
                    .attributes(attributes)
                    .build();
                mlToolSpec.addRuntimeResource(MCP_SYNC_CLIENT, client);
                mcpToolSpecs.add(mlToolSpec);
            }

            return mcpToolSpecs;
        } catch (Exception e) {
            throw new MLException("Unexpected error while getting MCP tools", e);
        }
    }

    /**
     * The default endpoint of MCP server SDKs before they moved to {@link org.opensearch.ml.common.CommonValue#MCP_DEFAULT_STREAMABLE_HTTP_ENDPOINT}
     * (Python {@code mcp} 1.11 and earlier, {@code fastmcp} 2.11 and earlier). Tried, on each call, when the connector
     * sets no endpoint and the server answered the default with an error, since such servers redirect to it and redirects
     * are not followed.
     */
    static final String LEGACY_DEFAULT_ENDPOINT = "/mcp/";

    /** A client for {@code endpoint} on the MCP server, initialized; closed again if initialization fails. */
    private McpSyncClient initializedClient(URI mcpServerUri, String endpoint, SSLContext sslContext) {
        Duration connectionTimeout = Duration.ofSeconds(super.getConnectorClientConfig().getConnectionTimeout());
        Duration readTimeout = Duration.ofSeconds(super.getConnectorClientConfig().getReadTimeout());

        Consumer<HttpRequest.Builder> headerConfig = builder -> {
            if (connector.getDecryptedHeaders() != null) {
                for (Map.Entry<String, String> entry : connector.getDecryptedHeaders().entrySet()) {
                    builder.header(entry.getKey(), entry.getValue());
                }
            }
            // Add MCP request headers from ThreadContext
            getMcpRequestHeaders(builder);
        };

        McpClientTransport transport = HttpClientStreamableHttpTransport
            .builder(connector.getUrl())
            .jsonMapper(JSON_MAPPER)
            .endpoint(endpoint)
            // On the transport builder: build() overwrites connectTimeout set on the client builder.
            .connectTimeout(connectionTimeout)
            .customizeClient(clientBuilder -> {
                // Never follow redirects: the target is not checked against the trusted endpoint regex or the
                // connector address settings, and a followed redirect reuses this SSLContext, so with mutual TLS
                // another host could be handed the client certificate.
                clientBuilder.followRedirects(HttpClient.Redirect.NEVER);
                if (sslContext != null) {
                    clientBuilder.sslContext(sslContext);
                }
            })
            .customizeRequest(headerConfig)
            .httpRequestCustomizer(McpServerAddressPolicy.requestGuard(mcpServerUri))
            .build();

        McpSyncClient client = McpClient
            .sync(transport)
            .requestTimeout(readTimeout)
            .capabilities(McpSchema.ClientCapabilities.builder().roots(false).build())
            .jsonSchemaValidator(JSON_SCHEMA_VALIDATOR)
            .build();
        try {
            client.initialize();
            return client;
        } catch (RuntimeException e) {
            client.close();
            throw e;
        }
    }

    /**
     * Whether the server answered with a response another path might not get. A refused or timed-out connection, a TLS
     * failure, an authorization error (401 or 403) and an {@link IllegalArgumentException} (a request the address checks
     * refused, or a response that is not JSON-RPC) are not path-specific, so another endpoint is not tried for them;
     * retrying an authorization error would only repeat a failed login.
     */
    static boolean serverResponded(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof ConnectException
                || t instanceof HttpTimeoutException
                || t instanceof TimeoutException
                || t instanceof SSLException
                || t instanceof McpHttpClientTransportAuthorizationException
                || t instanceof IllegalArgumentException) {
                return false;
            }
        }
        return true;
    }

    /**
     * The message of the innermost cause that has one, for an error that names both attempts, or the innermost cause's
     * type when it has no message (the JDK client's ConnectException often has none).
     */
    private static String rootMessage(Throwable failure) {
        Throwable innermost = failure;
        String message = failure.getMessage();
        for (Throwable t = failure.getCause(); t != null; t = t.getCause()) {
            innermost = t;
            if (t.getMessage() != null) {
                message = t.getMessage();
            }
        }
        return innermost.getMessage() == null ? innermost.toString() : message;
    }

    @Override
    public ScriptService getScriptService() {
        throw new UnsupportedOperationException("Not implemented.");
    }

    @Override
    public TokenBucket getRateLimiter() {
        throw new UnsupportedOperationException("Not implemented.");
    }

    @Override
    public Map<String, TokenBucket> getUserRateLimiterMap() {
        throw new UnsupportedOperationException("Not implemented.");
    }

    @Override
    public MLGuard getMlGuard() {
        throw new UnsupportedOperationException("Not implemented.");
    }

    @Override
    public Logger getLogger() {
        return log;
    }

    @Override
    public void invokeRemoteService(
        String action,
        MLInput mlInput,
        Map<String, String> parameters,
        String payload,
        ExecutionContext executionContext,
        ActionListener<Tuple<Integer, ModelTensors>> actionListener
    ) {
        throw new UnsupportedOperationException("Not implemented.");
    }

    @Override
    public void invokeRemoteServiceStream(
        String action,
        MLInput mlInput,
        Map<String, String> parameters,
        String payload,
        ExecutionContext executionContext,
        StreamPredictActionListener<MLTaskResponse, ?> actionListener
    ) {
        throw new UnsupportedOperationException("Streaming is not supported for MCP connector.");
    }
}
