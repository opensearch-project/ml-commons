/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.opensearch.ml.common.connector.ConnectorProtocols.HTTP;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.LLM_INTERFACE;
import static software.amazon.awssdk.http.SdkHttpMethod.DELETE;
import static software.amazon.awssdk.http.SdkHttpMethod.GET;
import static software.amazon.awssdk.http.SdkHttpMethod.POST;
import static software.amazon.awssdk.http.SdkHttpMethod.PUT;

import java.net.URI;
import java.security.AccessController;
import java.security.PrivilegedExceptionAction;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import org.apache.commons.text.StringEscapeUtils;
import org.apache.logging.log4j.Logger;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.support.ThreadedActionListener;
import org.opensearch.common.collect.Tuple;
import org.opensearch.common.util.TokenBucket;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.connector.CertificateProcessor;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.connector.auth.AuthConfigValidator;
import org.opensearch.ml.common.connector.auth.OAuth2AuthConfig;
import org.opensearch.ml.common.connector.auth.OAuth2Support;
import org.opensearch.ml.common.exception.MLException;
import org.opensearch.ml.common.httpclient.ConnectorAddressValidator;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.model.MLGuard;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.engine.algorithms.remote.oauth2.AuthorizationProvider;
import org.opensearch.ml.engine.algorithms.remote.oauth2.AuthorizationProviderFactory;
import org.opensearch.ml.engine.algorithms.remote.oauth2.TokenHandle;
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
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.async.AsyncExecuteRequest;
import software.amazon.awssdk.http.async.SdkAsyncHttpClient;

@Log4j2
@ConnectorExecutor(HTTP)
public class HttpJsonConnectorExecutor extends AbstractConnectorExecutor {
    public static final String NO_AUTHORIZATION_PROVIDER_FACTORY_MESSAGE =
        "The connector executor has no authorization provider factory, so it cannot send requests for a connector whose auth_config attaches a token";
    public static final String LLM_INTERFACE_REQUIRED_MESSAGE = LLM_INTERFACE + " is required for streaming";

    @Getter
    private HttpConnector connector;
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
    private volatile AuthorizationProviderFactory authorizationProviderFactory;
    private final AtomicReference<AuthorizationProvider> authorizationProvider = new AtomicReference<>();
    /** True when the connector's effective auth_config has a type that attaches a token. */
    private final boolean declaresAuthorization;
    /** True when the connector's own auth_config attaches it; the derived configuration of a legacy google_cloud connector does not count. */
    private final boolean declaresAuthConfig;

    private final CertificateProcessor certificateProcessor = new CertificateProcessor();
    // Cache manager for client lifecycle management
    private final MLHttpClientCacheManager cacheManager = new MLHttpClientCacheManager();

    @Setter
    @Getter
    private StreamTransportService streamTransportService;

    public HttpJsonConnectorExecutor(Connector connector) {
        super.initialize(connector);
        this.connector = (HttpConnector) connector;
        OAuth2AuthConfig authConfig = this.connector.getEffectiveAuthConfig();
        this.declaresAuthorization = authConfig != null && authConfig.getType().isActive();
        OAuth2AuthConfig ownAuthConfig = this.connector.getAuthConfig();
        this.declaresAuthConfig = ownAuthConfig != null && ownAuthConfig.getType().isActive();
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
        try {
            // The request is built from this URI, which passed the connector's URL checks.
            URI endpoint = connector.resolveActionEndpoint(action, parameters, trustedConnectorEndpointsRegex, legacyOriginAllowed());
            // Resolved before a token is requested: an action with an unsupported method costs no call to the identity provider.
            SdkHttpMethod method = httpMethod(action);
            Map<String, String> headers = connector.getHeadersWithRuntimeParameters(parameters);
            if (!declaresAuthorization) {
                send(action, method, endpoint, headers, parameters, payload, executionContext, actionListener);
                return;
            }
            // Checked before a token is requested, so a request that cannot be sent costs no call to the identity provider.
            AuthConfigValidator.requireHttps(endpoint, connector);
            AuthorizationProvider provider = authorizationProvider();
            ThreadContext.StoredContext context = client.threadPool().getThreadContext().newStoredContext(true);
            ActionListener<TokenHandle> sendWithToken = ActionListener.wrap(handle -> {
                Map<String, String> authorized = OAuth2Support.withBearer(headers, handle.value());
                ActionListener<Tuple<Integer, ModelTensors>> responseListener = refreshOnceOnUnauthorized(
                    provider,
                    handle,
                    action,
                    mlInput,
                    parameters,
                    payload,
                    executionContext,
                    actionListener
                );
                send(action, method, endpoint, authorized, parameters, payload, executionContext, responseListener);
            }, actionListener::onFailure);
            provider.authorizationValue(ActionListener.runBefore(sendWithToken, context::restore));
        } catch (RuntimeException e) {
            log.error("Fail to execute http connector", e);
            actionListener.onFailure(e);
        }
    }

    /** Builds the request from a URI that passed the connector's URL checks and the final headers, and sends it. */
    @SuppressWarnings("removal")
    private void send(
        String action,
        SdkHttpMethod method,
        URI endpoint,
        Map<String, String> headers,
        Map<String, String> parameters,
        String payload,
        ExecutionContext executionContext,
        ActionListener<Tuple<Integer, ModelTensors>> actionListener
    ) {
        try {
            if (method == POST) {
                log.debug("original payload to remote model: " + payload);
            }
            SdkHttpFullRequest request = ConnectorUtils.buildSdkRequest(action, endpoint, headers, parameters, payload, method);
            ThreadContext.StoredContext storedContext = client.threadPool().getThreadContext().newStoredContext(true);

            // TODO: We should have an idea to identify the source of the request(predict/agent execution),
            // but currently it's not easy, so reusing the predict thread pool won't harm anything.
            ThreadedActionListener<Tuple<Integer, ModelTensors>> threadedListener = createThreadedListener(log, actionListener);

            AsyncExecuteRequest executeRequest = AsyncExecuteRequest
                .builder()
                .request(request)
                .requestContentPublisher(new SimpleHttpContentPublisher(request))
                .responseHandler(
                    new MLSdkAsyncHttpResponseHandler(
                        executionContext,
                        ActionListener.runBefore(threadedListener, storedContext::restore),
                        parameters,
                        connector,
                        scriptService,
                        mlGuard,
                        action,
                        headers
                    )
                )
                .build();
            AccessController
                .doPrivileged((PrivilegedExceptionAction<CompletableFuture<Void>>) () -> getHttpClient().execute(executeRequest));
        } catch (RuntimeException e) {
            log.error("Fail to execute http connector", e);
            actionListener.onFailure(e);
        } catch (Throwable e) {
            log.error("Fail to execute http connector", e);
            actionListener.onFailure(new MLException("Fail to execute http connector", e));
        }
    }

    /** The method of {@code action} as the SDK names it; any other method is refused. */
    private SdkHttpMethod httpMethod(String action) {
        return switch (connector.getActionHttpMethod(action).toUpperCase(Locale.ROOT)) {
            case "POST" -> POST;
            case "GET" -> GET;
            case "PUT" -> PUT;
            case "DELETE" -> DELETE;
            default -> throw new IllegalArgumentException("unsupported http method");
        };
    }

    /**
     * Whether a connector whose own parameters give no origin for the action may still send under the deprecated setting.
     * Never for a connector whose auth_config attaches a token: no such connector predates the origin check, and the
     * token must not follow a host the request picks. A legacy google_cloud connector may predate the check, so its
     * derived configuration does not forfeit the allowance.
     */
    private boolean legacyOriginAllowed() {
        return !declaresAuthConfig && legacyActionUrlOriginEnabled.getAsBoolean();
    }

    /** The provider of this executor's connector, built on first use; the first instance published is the one kept. */
    private AuthorizationProvider authorizationProvider() {
        AuthorizationProvider provider = authorizationProvider.get();
        if (provider == null) {
            AuthorizationProviderFactory factory = authorizationProviderFactory;
            if (factory == null) {
                // A caller that builds executors itself must pass the node's factory; name the gap instead of failing on a null.
                throw new IllegalStateException(NO_AUTHORIZATION_PROVIDER_FACTORY_MESSAGE);
            }
            // Two first requests may each build one; the first to be published wins, so a request sent again after a
            // 401 reads the instance that issued its token and dropped it.
            authorizationProvider.compareAndSet(null, factory.providerFor(connector));
            provider = authorizationProvider.get();
        }
        return provider;
    }

    /** The response listener of a request that carried {@code handle}'s token. */
    private ActionListener<Tuple<Integer, ModelTensors>> refreshOnceOnUnauthorized(
        AuthorizationProvider provider,
        TokenHandle handle,
        String action,
        MLInput mlInput,
        Map<String, String> parameters,
        String payload,
        ExecutionContext executionContext,
        ActionListener<Tuple<Integer, ModelTensors>> actionListener
    ) {
        return ActionListener.delegateResponse(actionListener, (listener, e) -> {
            // Sent again at most once per request, and only when the provider dropped or replaced the token.
            if (isUnauthorized(e) && dropped(provider, handle, e) && executionContext.getTokenRefreshUsed().compareAndSet(false, true)) {
                invokeRemoteService(action, mlInput, parameters, payload, executionContext, listener);
            } else {
                listener.onFailure(e);
            }
        });
    }

    /**
     * Whether the provider dropped or replaced {@code handle}'s token after a 401. A provider that throws instead counts as
     * keeping it: the request ends with the 401, which carries the provider's exception as suppressed, rather than
     * leaving the listener without an answer.
     */
    private static boolean dropped(AuthorizationProvider provider, TokenHandle handle, Exception unauthorized) {
        try {
            return provider.invalidate(handle);
        } catch (RuntimeException e) {
            log.warn("Dropping the OAuth2 token after a 401 failed: {}", e.getClass().getSimpleName());
            unauthorized.addSuppressed(e);
            return false;
        }
    }

    private static boolean isUnauthorized(Exception e) {
        return e instanceof OpenSearchStatusException status && status.status() == RestStatus.UNAUTHORIZED;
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
            // The request is built from this URI, which passed the connector's URL checks.
            URI endpoint = connector.resolveActionEndpoint(action, parameters, trustedConnectorEndpointsRegex, legacyOriginAllowed());

            String declaredInterface = parameters.get(LLM_INTERFACE);
            if (declaredInterface == null) {
                throw new IllegalArgumentException(LLM_INTERFACE_REQUIRED_MESSAGE);
            }
            String llmInterface = StringEscapeUtils.unescapeJava(declaredInterface.trim().toLowerCase(Locale.ROOT));
            validateLLMInterface(llmInterface);

            Map<String, String> headers = connector.getHeadersWithRuntimeParameters(parameters);
            if (!declaresAuthorization) {
                startStream(llmInterface, endpoint, headers, null, parameters, payload, actionListener);
                return;
            }
            // Checked before a token is requested, so a request that cannot be sent costs no call to the identity provider.
            AuthConfigValidator.requireHttps(endpoint, connector);
            AuthorizationProvider provider = authorizationProvider();
            ThreadContext.StoredContext context = client.threadPool().getThreadContext().newStoredContext(true);
            // A 401 ends the stream and discards this token unless it is younger than ten seconds; the stream is not sent again.
            ActionListener<TokenHandle> streamWithToken = ActionListener.wrap(handle -> {
                Map<String, String> authorized = OAuth2Support.withBearer(headers, handle.value());
                Runnable onUnauthorized = () -> {
                    // The stream reports its 401 after this runs, so an exception here must not escape.
                    try {
                        provider.invalidate(handle);
                    } catch (RuntimeException e) {
                        log.warn("Dropping the OAuth2 token after a 401 failed: {}", e.getClass().getSimpleName());
                    }
                };
                startStream(llmInterface, endpoint, authorized, onUnauthorized, parameters, payload, actionListener);
            }, e -> streamFailed(e, actionListener));
            provider.authorizationValue(ActionListener.runBefore(streamWithToken, context::restore));
        } catch (Exception e) {
            streamFailed(e, actionListener);
        }
    }

    private void startStream(
        String llmInterface,
        URI endpoint,
        Map<String, String> headers,
        Runnable onUnauthorized,
        Map<String, String> parameters,
        String payload,
        StreamPredictActionListener<MLTaskResponse, ?> actionListener
    ) {
        StreamingHandler handler = StreamingHandlerFactory
            .createHandler(
                llmInterface,
                connector,
                null,
                super.getConnectorClientConfig(),
                parameters,
                new ConnectorAddressValidator(connectorPrivateIpEnabled, connectorTrustedPrivateEndpoints, connectorRestrictedIpPatterns),
                onUnauthorized
            );
        handler.startStream(endpoint, headers, parameters, payload, actionListener);
    }

    private static void streamFailed(Exception e, StreamPredictActionListener<MLTaskResponse, ?> actionListener) {
        log.error("Failed to execute streaming", e);
        // A refusal keeps its status and an argument error its message, as on the request path.
        if (e instanceof OpenSearchStatusException || e instanceof IllegalArgumentException) {
            actionListener.onFailure(e);
        } else {
            actionListener.onFailure(new MLException("Fail to execute streaming", e));
        }
    }

    /** The interfaces the streaming handler factory serves over HTTP; the list lives there. */
    private static void validateLLMInterface(String llmInterface) {
        if (!StreamingHandlerFactory.HTTP_STREAMING_INTERFACES.contains(llmInterface)) {
            throw new IllegalArgumentException(String.format("Unsupported llm interface: %s", llmInterface));
        }
    }

    @VisibleForTesting
    protected SdkAsyncHttpClient getHttpClient() {
        // Use cache manager for client lifecycle management
        SdkAsyncHttpClient httpClient = cacheManager
            .getOrCreateHttpClient(connector, super.getConnectorClientConfig(), client, this::createHttpClient);

        // Store in inherited httpClientRef for compatibility with AbstractConnectorExecutor.close()
        // This ensures proper resource cleanup when the executor is closed
        super.httpClientRef.set(httpClient);

        return httpClient;
    }

    /**
     * Create a new HTTP client with current configuration.
     */
    private SdkAsyncHttpClient createHttpClient() {
        return MLHttpClientCacheManager
            .createHttpClient(
                connector,
                super.getConnectorClientConfig(),
                certificateProcessor,
                connectorPrivateIpEnabled,
                connectorTrustedPrivateEndpoints,
                connectorRestrictedIpPatterns
            );
    }

    /**
     * Override close() to properly clean up resources managed by the cache manager.
     * This prevents resource leaks by ensuring both the cache manager and inherited
     * httpClientRef are properly closed.
     */
    @Override
    public void close() {
        // Close the cache manager first to handle any deferred cleanup
        cacheManager.close();

        // Call parent close() to handle inherited httpClientRef
        super.close();
    }
}
