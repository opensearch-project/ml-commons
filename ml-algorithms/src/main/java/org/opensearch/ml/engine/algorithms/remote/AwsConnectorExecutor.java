
/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.opensearch.ml.common.connector.ConnectorProtocols.AWS_SIGV4;
import static org.opensearch.ml.engine.algorithms.agent.AgentUtils.LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.LLM_INTERFACE;
import static software.amazon.awssdk.http.SdkHttpMethod.DELETE;
import static software.amazon.awssdk.http.SdkHttpMethod.GET;
import static software.amazon.awssdk.http.SdkHttpMethod.POST;
import static software.amazon.awssdk.http.SdkHttpMethod.PUT;

import java.net.URI;
import java.security.AccessController;
import java.security.PrivilegedExceptionAction;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import org.apache.commons.text.StringEscapeUtils;
import org.apache.logging.log4j.Logger;
import org.opensearch.action.support.ThreadedActionListener;
import org.opensearch.common.collect.Tuple;
import org.opensearch.common.util.TokenBucket;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.ml.common.connector.AwsConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.exception.MLException;
import org.opensearch.ml.common.httpclient.MLHttpClientFactory;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.model.MLGuard;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.engine.algorithms.remote.streaming.StreamPredictActionListener;
import org.opensearch.ml.engine.algorithms.remote.streaming.StreamingHandler;
import org.opensearch.ml.engine.algorithms.remote.streaming.StreamingHandlerFactory;
import org.opensearch.ml.engine.annotation.ConnectorExecutor;
import org.opensearch.script.ScriptService;
import org.opensearch.transport.StreamTransportService;
import org.opensearch.transport.client.Client;

import com.google.common.annotations.VisibleForTesting;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;
import software.amazon.awssdk.core.internal.http.async.SimpleHttpContentPublisher;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

@Log4j2
@ConnectorExecutor(AWS_SIGV4)
public class AwsConnectorExecutor extends AbstractConnectorExecutor {

    @Getter
    private AwsConnector connector;
    @Setter
    @Getter
    private ScriptService scriptService;
    @Setter
    @Getter
    private TokenBucket rateLimiter;
    @Setter
    @Getter
    private Map<String, TokenBucket> userRateLimiterMap;
    @Setter
    @Getter
    private Client client;
    @Setter
    @Getter
    private MLGuard mlGuard;

    @Setter
    private volatile boolean connectorPrivateIpEnabled;
    @Setter
    private volatile List<Pattern> connectorTrustedPrivateEndpoints;
    @Setter
    private volatile List<Pattern> connectorRestrictedIpPatterns;

    @Setter
    @Getter
    private volatile List<String> trustedConnectorEndpointsRegex;
    @Setter
    private volatile BooleanSupplier legacyActionUrlOriginEnabled = () -> false;

    @Setter
    @Getter
    private StreamTransportService streamTransportService;

    public AwsConnectorExecutor(Connector connector) {
        super.initialize(connector);
        this.connector = (AwsConnector) connector;
    }

    @Override
    public Logger getLogger() {
        return log;
    }

    @SuppressWarnings("removal")
    @Override
    public void invokeRemoteService(
        String action,
        MLInput mlInput,
        Map<String, String> parameters,
        String payload,
        ExecutionContext executionContext,
        ActionListener<Tuple<Integer, ModelTensors>> actionListener
    ) {
        try {
            // The request is built from this URI, which passed the connector's URL checks.
            URI endpoint = connector
                .resolveActionEndpoint(action, parameters, trustedConnectorEndpointsRegex, legacyActionUrlOriginEnabled.getAsBoolean());
            Map<String, String> headers = connector.getHeadersWithRuntimeParameters(parameters);

            SdkHttpFullRequest request;
            switch (connector.getActionHttpMethod(action).toUpperCase(Locale.ROOT)) {
                case "POST":
                    log.debug("original payload to remote model: " + payload);
                    request = ConnectorUtils.buildSdkRequest(action, endpoint, headers, parameters, payload, POST);
                    break;
                case "GET":
                    request = ConnectorUtils.buildSdkRequest(action, endpoint, headers, parameters, payload, GET);
                    break;
                case "PUT":
                    request = ConnectorUtils.buildSdkRequest(action, endpoint, headers, parameters, payload, PUT);
                    break;
                case "DELETE":
                    request = ConnectorUtils.buildSdkRequest(action, endpoint, headers, parameters, payload, DELETE);
                    break;
                default:
                    throw new IllegalArgumentException("unsupported http method");
            }
            ThreadContext.StoredContext storedContext = client.threadPool().getThreadContext().newStoredContext(true);

            // TODO: We should have an idea to identify the source of the request(predict/agent execution),
            // but currently it's not easy, so reusing the predict thread pool won't harm anything.
            ThreadedActionListener<Tuple<Integer, ModelTensors>> threadedListener = createThreadedListener(log, actionListener);

            AsyncExecuteRequest executeRequest = AsyncExecuteRequest
                .builder()
                .request(signRequest(request))
                .requestContentPublisher(new SimpleHttpContentPublisher(request))
                .responseHandler(
                    new MLSdkAsyncHttpResponseHandler(
                        executionContext,
                        ActionListener.runBefore(threadedListener, storedContext::restore), // Restore context before calling listener,
                        parameters,
                        connector,
                        scriptService,
                        mlGuard,
                        action
                    )
                )
                .build();
            AccessController
                .doPrivileged((PrivilegedExceptionAction<CompletableFuture<Void>>) () -> getHttpClient().execute(executeRequest));
        } catch (RuntimeException exception) {
            log.error("Failed to execute {} in aws connector: {}", action, exception.getMessage(), exception);
            actionListener.onFailure(exception);
        } catch (Throwable e) {
            log.error("Failed to execute {} in aws connector", action, e);
            actionListener.onFailure(new MLException("Fail to execute " + action + " in aws connector", e));
        }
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
        try {
            // The same checks as the non-streaming call; the Bedrock handler sends to the connector's region, not to this URI.
            URI endpoint = connector
                .resolveActionEndpoint(action, parameters, trustedConnectorEndpointsRegex, legacyActionUrlOriginEnabled.getAsBoolean());

            String llmInterface = parameters.get(LLM_INTERFACE);
            if (llmInterface == null || llmInterface.isBlank()) {
                throw new IllegalArgumentException(LLM_INTERFACE + " is required for streaming");
            }
            llmInterface = llmInterface.trim().toLowerCase(Locale.ROOT);
            llmInterface = StringEscapeUtils.unescapeJava(llmInterface);
            validateLLMInterface(llmInterface);

            StreamingHandler handler = StreamingHandlerFactory.createHandler(llmInterface, connector, getHttpClient(), null, parameters);
            // The Bedrock handler sends through the SDK client, which signs the request; it takes no request headers.
            handler.startStream(endpoint, Map.of(), parameters, payload, actionListener);
        } catch (IllegalArgumentException e) {
            // An argument error keeps its message, as on the http streaming path.
            log.error("Invalid streaming request", e);
            actionListener.onFailure(e);
        } catch (Exception e) {
            log.error("Failed to execute streaming", e);
            actionListener.onFailure(new MLException("Fail to execute streaming", e));
        }
    }

    private SdkHttpFullRequest signRequest(SdkHttpFullRequest request) {
        String accessKey = connector.getAccessKey();
        String secretKey = connector.getSecretKey();
        String sessionToken = connector.getSessionToken();
        String signingName = connector.getServiceName();
        String region = connector.getRegion();

        return ConnectorUtils.signRequest(request, accessKey, secretKey, sessionToken, signingName, region);
    }

    private void validateLLMInterface(String llmInterface) {
        switch (llmInterface) {
            case LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE:
                break;
            default:
                throw new IllegalArgumentException(String.format("Unsupported llm interface: %s", llmInterface));
        }
    }

    @VisibleForTesting
    protected SdkAsyncHttpClient getHttpClient() {
        if (httpClientRef.get() == null) {
            Duration connectionTimeout = Duration.ofSeconds(super.getConnectorClientConfig().getConnectionTimeout());
            Duration readTimeout = Duration.ofSeconds(super.getConnectorClientConfig().getReadTimeout());
            Integer maxConnection = super.getConnectorClientConfig().getMaxConnections();
            Boolean skipSslVerification = super.getConnectorClientConfig().getSkipSslVerification();
            boolean skipSslVerificationValue = skipSslVerification != null ? skipSslVerification : false;
            if (skipSslVerificationValue) {
                log.warn("SSL certificate verification is DISABLED for connector {}", connector.getName());
            }
            log
                .info(
                    "AwsConnectorExecutor creating HTTP client for connector: {} - maxConnections: {}, connectionTimeout: {}s, readTimeout: {}s",
                    connector.getName(),
                    maxConnection,
                    super.getConnectorClientConfig().getConnectionTimeout(),
                    super.getConnectorClientConfig().getReadTimeout()
                );
            this.httpClientRef
                .compareAndSet(
                    null,
                    MLHttpClientFactory
                        .getAsyncHttpClient(
                            connectionTimeout,
                            readTimeout,
                            maxConnection,
                            connectorPrivateIpEnabled,
                            connectorTrustedPrivateEndpoints,
                            connectorRestrictedIpPatterns,
                            skipSslVerificationValue
                        )
                );
        }
        return httpClientRef.get();
    }
}
