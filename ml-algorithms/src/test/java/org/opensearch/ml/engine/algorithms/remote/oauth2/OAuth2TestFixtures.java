/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote.oauth2;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.connector.auth.OAuth2AuthConfig.CLIENT_AUTH_METHOD_CLIENT_SECRET_POST;
import static org.opensearch.ml.common.connector.auth.OAuth2AuthConfig.CLIENT_AUTH_METHOD_NONE;
import static org.opensearch.ml.common.connector.auth.OAuth2AuthConfig.CLIENT_AUTH_METHOD_PRIVATE_KEY_JWT;
import static org.opensearch.ml.common.connector.auth.OAuth2AuthConfig.GRANT_TYPE_JWT_BEARER;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_CONNECTOR_AUTH_DISABLED_MESSAGE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_CONNECTOR_AUTH_ENABLED;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_CONNECTOR_OAUTH2_EXTENSION_GRANTS;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_VERTEXAI_ADC_ENABLED;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED;
import static org.opensearch.ml.engine.algorithms.remote.RemoteConnectorExecutor.RETRY_EXECUTOR;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.opensearch.common.CheckedRunnable;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.core.action.ActionListener;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorClientConfig;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.GoogleCloudConnector;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.connector.auth.ExtensionGrantAllowlist;
import org.opensearch.ml.common.connector.auth.OAuth2AuthConfig;
import org.opensearch.ml.common.connector.auth.TokenEndpointAllowlist;
import org.opensearch.ml.common.httpclient.ConnectorAddressValidator;
import org.opensearch.ml.common.httpclient.TokenEndpointAddressValidator;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.test.MockLogAppender;
import org.opensearch.threadpool.FixedExecutorBuilder;
import org.opensearch.threadpool.TestThreadPool;
import org.opensearch.threadpool.ThreadPool;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Fixtures shared by the OAuth2 tests of this module. No fixture resolves a name or opens a connection. */
public final class OAuth2TestFixtures {

    private OAuth2TestFixtures() {}

    /** A literal documentation address, so that no test resolves a name. */
    public static final String PUBLIC_TOKEN_HOST = "203.0.113.10";
    public static final String PUBLIC_TOKEN_URL = "https://" + PUBLIC_TOKEN_HOST + "/token";
    /** A trusted token endpoint pattern that matches {@link #PUBLIC_TOKEN_URL} only. */
    public static final String PUBLIC_TOKEN_URL_PATTERN = "^https://203\\.0\\.113\\.10/token$";
    public static final String CLIENT_ID = "app";
    /** Looks like a secret; no message or log line may echo it. */
    public static final String CLIENT_SECRET = "s3cr3t-value-never-echoed";
    /** A token endpoint response with a token and a lifetime. */
    public static final String TOKEN_RESPONSE = "{\"access_token\":\"tok-1\",\"token_type\":\"Bearer\",\"expires_in\":3599}";

    /** Writes JSON with single quotes for readability. */
    public static String json(String singleQuoted) {
        return singleQuoted.replace('\'', '"');
    }

    /**
     * An oauth2 configuration with the given token URL, method and extra members (single-quoted JSON), the client id
     * {@link #CLIENT_ID} and the secret referenced as {@code ${credential.client_secret}}, as JSON.
     */
    public static String block(String tokenUrl, String method, String members) {
        return json(
            "{'type':'oauth2','token_url':'"
                + tokenUrl
                + "','client_auth_method':'"
                + method
                + "','client_id':'"
                + CLIENT_ID
                + "','client_secret':'${credential.client_secret}'"
                + (members.isEmpty() ? "" : "," + members)
                + "}"
        );
    }

    /** The parsed {@link #block}. */
    public static OAuth2AuthConfig config(String tokenUrl, String method, String members) {
        return parse(block(tokenUrl, method, members));
    }

    /** The configuration the JSON object {@code json} denotes, parsed as a request is; single quotes are accepted. */
    @SuppressWarnings("unchecked")
    public static OAuth2AuthConfig parse(String json) {
        return OAuth2AuthConfig.parse(StringUtils.MAPPER.readValue(json(json), LinkedHashMap.class));
    }

    /** {@link #config(String, String, String)} for {@link #PUBLIC_TOKEN_URL}. */
    public static OAuth2AuthConfig config(String method, String members) {
        return config(PUBLIC_TOKEN_URL, method, members);
    }

    public static OAuth2AuthConfig config(String method) {
        return config(method, "");
    }

    /** A snapshot of every key of {@code credential}. */
    public static CredentialSnapshot snapshot(Map<String, String> credential) {
        return CredentialSnapshot.of(credential, credential.keySet());
    }

    /** The credential {@link #config} references. */
    public static CredentialSnapshot clientSecret() {
        return snapshot(Map.of("client_secret", CLIENT_SECRET));
    }

    /** The issuer of the jwt-bearer configurations: a service account. */
    public static final String ISSUER = "svc@project.iam.gserviceaccount.com";
    /** The credential key the jwt-bearer configurations reference for their private key. */
    public static final String PRIVATE_KEY_KEY = "private_key";
    /** A key in a form the signer refuses, PKCS#1; its body looks like key material that no message or log line may echo. */
    public static final String PKCS1_PEM = "-----BEGIN RSA PRIVATE KEY-----\nMIIBOgIBAAJBAKnever-echoed\n-----END RSA PRIVATE KEY-----";

    /**
     * A jwt-bearer configuration for {@link #PUBLIC_TOKEN_URL}: the grant, {@code client_auth_method} none, the extra
     * members {@code members} (single-quoted JSON) and a jwt block with the issuer {@link #ISSUER}, the key referenced as
     * {@code ${credential.private_key}} and the extra block members {@code jwtMembers}, as JSON.
     */
    public static String jwtBearerBlock(String members, String jwtMembers) {
        return json(
            "{'type':'oauth2','token_url':'"
                + PUBLIC_TOKEN_URL
                + "','grant_type':'"
                + GRANT_TYPE_JWT_BEARER
                + "','client_auth_method':'"
                + CLIENT_AUTH_METHOD_NONE
                + "'"
                + (members.isEmpty() ? "" : "," + members)
                + ",'jwt':{'issuer':'"
                + ISSUER
                + "','private_key':'${credential."
                + PRIVATE_KEY_KEY
                + "}'"
                + (jwtMembers.isEmpty() ? "" : "," + jwtMembers)
                + "}}"
        );
    }

    /** The parsed {@link #jwtBearerBlock}. */
    public static OAuth2AuthConfig jwtBearerConfig(String members, String jwtMembers) {
        return parse(jwtBearerBlock(members, jwtMembers));
    }

    /** The smallest jwt-bearer configuration: no client id, no subject, no audience, the default algorithm and lifetime. */
    public static OAuth2AuthConfig jwtBearerConfig() {
        return jwtBearerConfig("", "");
    }

    /**
     * A private_key_jwt configuration for {@link #PUBLIC_TOKEN_URL}: the client id {@code clientId}, the extra members
     * {@code members} (single-quoted JSON) and a jwt block with the key referenced as {@code ${credential.private_key}}.
     */
    public static OAuth2AuthConfig privateKeyJwtConfig(String clientId, String members) {
        return parse(
            "{'type':'oauth2','token_url':'"
                + PUBLIC_TOKEN_URL
                + "','client_auth_method':'"
                + CLIENT_AUTH_METHOD_PRIVATE_KEY_JWT
                + "','client_id':'"
                + clientId
                + "'"
                + (members.isEmpty() ? "" : "," + members)
                + ",'jwt':{'private_key':'${credential."
                + PRIVATE_KEY_KEY
                + "}'}}"
        );
    }

    /** The extension grant of IBM Cloud IAM, which exchanges an API key for a token. */
    public static final String APIKEY_GRANT = "urn:ibm:params:oauth:grant-type:apikey";
    /** The credential key the extension grant configurations reference for the API key. */
    public static final String APIKEY_KEY = "apikey";

    /**
     * An extension grant configuration for {@link #PUBLIC_TOKEN_URL} as IBM Cloud IAM takes it: {@link #APIKEY_GRANT},
     * {@code client_auth_method} none, the extra members {@code members} (single-quoted JSON) and the API key referenced
     * as {@code ${credential.apikey}} in {@code token_request_params}.
     */
    public static OAuth2AuthConfig extensionGrantConfig(String members) {
        return parse(
            "{'type':'oauth2','token_url':'"
                + PUBLIC_TOKEN_URL
                + "','grant_type':'"
                + APIKEY_GRANT
                + "','client_auth_method':'"
                + CLIENT_AUTH_METHOD_NONE
                + "'"
                + (members.isEmpty() ? "" : "," + members)
                + ",'token_request_params':{'"
                + APIKEY_KEY
                + "':'${credential."
                + APIKEY_KEY
                + "}'}}"
        );
    }

    /** Generated once, since key generation is slow; loaded only by the tests that sign. */
    private static final class Keys {
        static final KeyPair RSA = generate("RSA", 2048);
        /** On P-256, the JDK's curve of 256 bits. */
        static final KeyPair EC = generate("EC", 256);

        private static KeyPair generate(String algorithm, int keySize) {
            try {
                KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
                generator.initialize(keySize);
                return generator.generateKeyPair();
            } catch (GeneralSecurityException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** The public half of the key {@link #rsaPkcs8Pem()} holds, for verifying what it signed. */
    public static PublicKey rsaPublicKey() {
        return Keys.RSA.getPublic();
    }

    /** An unencrypted PKCS#8 PEM document holding an RSA key, with its body in 64-character lines as a key file has it. */
    public static String rsaPkcs8Pem() {
        return pem(Keys.RSA);
    }

    /** The public half of the key {@link #ecPkcs8Pem()} holds. */
    public static PublicKey ecPublicKey() {
        return Keys.EC.getPublic();
    }

    /** {@link #rsaPkcs8Pem()} for an EC key on P-256, the key ES256 signs with. */
    public static String ecPkcs8Pem() {
        return pem(Keys.EC);
    }

    private static String pem(KeyPair keys) {
        String body = Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(keys.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    /** The credential the jwt-bearer configurations reference: {@link #PRIVATE_KEY_KEY} holding {@code pem}. */
    public static Map<String, String> privateKeyCredential(String pem) {
        return Map.of(PRIVATE_KEY_KEY, pem);
    }

    /** The snapshot of {@link #privateKeyCredential} holding {@link #rsaPkcs8Pem()}. */
    public static CredentialSnapshot privateKey() {
        return snapshot(privateKeyCredential(rsaPkcs8Pem()));
    }

    /** The header the predict action of {@link #connector} defines. */
    public static final Map<String, String> ACTION_HEADERS = Map.of("x-api-version", "1");

    /**
     * An http connector holding {@code authConfig}, with one predict action to {@code actionUrl} carrying
     * {@link #ACTION_HEADERS}, decrypted as executors receive it: the decrypted credential is the one
     * {@link #clientSecret} reads.
     */
    public static HttpConnector connector(OAuth2AuthConfig authConfig, String actionUrl) {
        return connector(authConfig, actionUrl, Map.of("client_secret", CLIENT_SECRET));
    }

    /** {@link #connector(OAuth2AuthConfig, String)} whose credential, stored and decrypted alike, is {@code credential}. */
    public static HttpConnector connector(OAuth2AuthConfig authConfig, String actionUrl, Map<String, String> credential) {
        HttpConnector connector = HttpConnector
            .builder()
            .name("c")
            .version("1")
            .protocol(ConnectorProtocols.HTTP)
            .parameters(new HashMap<>())
            .credential(credential)
            .authConfig(authConfig)
            .actions(
                List
                    .of(
                        ConnectorAction
                            .builder()
                            .actionType(ConnectorAction.ActionType.PREDICT)
                            .method("POST")
                            .url(actionUrl)
                            .headers(ACTION_HEADERS)
                            .requestBody("{}")
                            .build()
                    )
            )
            .build();
        connector
            .decrypt(
                ConnectorAction.ActionType.PREDICT.name(),
                (values, tenantId, listener) -> listener.onResponse(values),
                null,
                ActionListener.wrap(decrypted -> {}, e -> {
                    throw new AssertionError(e);
                })
            );
        return connector;
    }

    /** {@link #connector} with a client_secret_post configuration for {@link #PUBLIC_TOKEN_URL}. */
    public static HttpConnector oauth2Connector(String actionUrl) {
        return connector(config(CLIENT_AUTH_METHOD_CLIENT_SECRET_POST), actionUrl);
    }

    /** {@link #connector} with {@link #jwtBearerConfig()} and a credential holding {@link #rsaPkcs8Pem()}. */
    public static HttpConnector jwtBearerConnector(String actionUrl) {
        return connector(jwtBearerConfig(), actionUrl, privateKeyCredential(rsaPkcs8Pem()));
    }

    /**
     * A google_cloud connector with the given parameters, credential and explicit configuration (each possibly null), one
     * predict action to {@code actionUrl} and no headers, decrypted as executors receive it.
     */
    public static GoogleCloudConnector googleConnector(
        Map<String, String> parameters,
        Map<String, String> credential,
        OAuth2AuthConfig authConfig,
        String actionUrl
    ) {
        return googleConnector(parameters, credential, authConfig, actionUrl, null);
    }

    /** As above, with the connector's client config. */
    public static GoogleCloudConnector googleConnector(
        Map<String, String> parameters,
        Map<String, String> credential,
        OAuth2AuthConfig authConfig,
        String actionUrl,
        ConnectorClientConfig clientConfig
    ) {
        return googleConnector(parameters, credential, authConfig, actionUrl, clientConfig, null);
    }

    /** As above, with the headers of the predict action. */
    public static GoogleCloudConnector googleConnector(
        Map<String, String> parameters,
        Map<String, String> credential,
        OAuth2AuthConfig authConfig,
        String actionUrl,
        ConnectorClientConfig clientConfig,
        Map<String, String> headers
    ) {
        GoogleCloudConnector connector = GoogleCloudConnector
            .googleCloudConnectorBuilder()
            .name("gcp")
            .version("1")
            .protocol(ConnectorProtocols.GOOGLE_CLOUD)
            .parameters(parameters == null ? null : new HashMap<>(parameters))
            .credential(credential)
            .authConfig(authConfig)
            .connectorClientConfig(clientConfig)
            .actions(
                List
                    .of(
                        ConnectorAction
                            .builder()
                            .actionType(ConnectorAction.ActionType.PREDICT)
                            .method("POST")
                            .url(actionUrl)
                            .headers(headers)
                            .requestBody("{}")
                            .build()
                    )
            )
            .build();
        connector
            .decrypt(
                ConnectorAction.ActionType.PREDICT.name(),
                (values, tenantId, listener) -> listener.onResponse(values),
                null,
                ActionListener.wrap(decrypted -> {}, e -> {
                    throw new AssertionError(e);
                })
            );
        return connector;
    }

    /**
     * The legacy service account credential: {@link #rsaPkcs8Pem()} as the key, {@link #ISSUER} as the account and
     * {@code tokenUri} as the token URI when there is one.
     */
    public static Map<String, String> serviceAccountCredential(String tokenUri) {
        Map<String, String> credential = new HashMap<>();
        credential.put(GoogleCloudConnector.PRIVATE_KEY_FIELD, rsaPkcs8Pem());
        credential.put(GoogleCloudConnector.CLIENT_EMAIL_FIELD, ISSUER);
        if (tokenUri != null) {
            credential.put(GoogleCloudConnector.TOKEN_URI_FIELD, tokenUri);
        }
        return credential;
    }

    /** A legacy service account connector whose token URI is {@link #PUBLIC_TOKEN_URL}, so that its token request stays local. */
    public static GoogleCloudConnector googleServiceAccountConnector(String actionUrl) {
        return googleConnector(null, serviceAccountCredential(PUBLIC_TOKEN_URL), null, actionUrl);
    }

    /** A legacy connector using application default credentials. */
    public static GoogleCloudConnector googleAdcConnector(String actionUrl) {
        return googleConnector(Map.of(GoogleCloudConnector.AUTH_MODE_FIELD, GoogleCloudConnector.AUTH_MODE_ADC), null, null, actionUrl);
    }

    /**
     * Cluster settings with the settings the token engine follows: plugins.ml_commons.connector.auth_enabled and
     * plugins.ml_commons.connector.vertexai_enabled, both on, and plugins.ml_commons.trusted_oauth2_token_endpoints_regex,
     * trusting {@link #PUBLIC_TOKEN_URL}.
     */
    public static ClusterSettings clusterSettings() {
        Settings nodeSettings = Settings
            .builder()
            .put(ML_COMMONS_CONNECTOR_AUTH_ENABLED.getKey(), true)
            .put(ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED.getKey(), true)
            .put(ML_COMMONS_VERTEXAI_ADC_ENABLED.getKey(), true)
            .putList(ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX.getKey(), PUBLIC_TOKEN_URL_PATTERN)
            .build();
        return new ClusterSettings(
            nodeSettings,
            Set
                .of(
                    ML_COMMONS_CONNECTOR_AUTH_ENABLED,
                    ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED,
                    ML_COMMONS_VERTEXAI_ADC_ENABLED,
                    ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX,
                    ML_COMMONS_CONNECTOR_OAUTH2_EXTENSION_GRANTS
                )
        );
    }

    /** Feature settings whose connector flags and trusted token endpoints are those of {@code clusterSettings}. */
    public static MLFeatureEnabledSetting featureSettings(ClusterSettings clusterSettings) {
        MLFeatureEnabledSetting settings = mock(MLFeatureEnabledSetting.class);
        when(settings.isConnectorAuthEnabled()).thenAnswer(invocation -> clusterSettings.get(ML_COMMONS_CONNECTOR_AUTH_ENABLED));
        when(settings.isVertexAIConnectorEnabled()).thenAnswer(invocation -> clusterSettings.get(ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED));
        when(settings.isVertexAIAdcEnabled()).thenAnswer(invocation -> clusterSettings.get(ML_COMMONS_VERTEXAI_ADC_ENABLED));
        when(settings.getTrustedOAuth2TokenEndpoints())
            .thenAnswer(invocation -> new TokenEndpointAllowlist(clusterSettings.get(ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX)));
        when(settings.getOAuth2ExtensionGrants())
            .thenAnswer(invocation -> new ExtensionGrantAllowlist(clusterSettings.get(ML_COMMONS_CONNECTOR_OAUTH2_EXTENSION_GRANTS)));
        return settings;
    }

    /** A gate that is always open. */
    public static final Gate OPEN = () -> null;

    /** The gate of the connector auth flag, {@code authEnabled} standing for it. */
    public static Gate connectorAuthGate(BooleanSupplier authEnabled) {
        return Gate.of(authEnabled, ML_COMMONS_CONNECTOR_AUTH_DISABLED_MESSAGE);
    }

    public static TokenEndpointAllowlist allowAll() {
        return new TokenEndpointAllowlist(List.of(".*"));
    }

    public static TokenEndpointAllowlist allowNone() {
        return new TokenEndpointAllowlist(List.of());
    }

    /** What a scripted transport answers to one call. */
    @FunctionalInterface
    public interface Reply {
        Response answer(Request request) throws IOException;
    }

    public static Reply reply(int status, byte[] body) {
        return request -> new Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("scripted")
            .body(ResponseBody.create(body, MediaType.get("application/json")))
            .build();
    }

    public static Reply reply(int status, String body) {
        return reply(status, body.getBytes(StandardCharsets.UTF_8));
    }

    public static Reply fail(IOException e) {
        return request -> { throw e; };
    }

    /**
     * A transport whose calls never leave the JVM: an application interceptor adds each request to {@code recorded} and
     * answers it with the next of {@code replies}.
     */
    public static OkHttpClient scriptedTransport(List<Request> recorded, Reply... replies) {
        Queue<Reply> queue = new ArrayDeque<>(List.of(replies));
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            recorded.add(chain.request());
            Reply next;
            synchronized (queue) {
                next = queue.remove();
            }
            return next.answer(chain.request());
        }).build();
    }

    /**
     * A token client over {@code transport} whose address checks allow private addresses, refuse port 9200 and read this
     * host's interface addresses.
     */
    public static OAuth2TokenClient tokenClient(OkHttpClient transport, ThreadPool threadPool) {
        TokenEndpointAddressValidator addresses = new TokenEndpointAddressValidator(
            () -> new ConnectorAddressValidator(true, null, null),
            Set.of(9200)
        );
        return new OAuth2TokenClient(transport, addresses, threadPool, () -> 3600);
    }

    /** A handle for {@code value} that no cache entry holds; {@code authEnabled} stands for the connector auth flag. */
    public static TokenHandle handle(String value, BooleanSupplier authEnabled) {
        return new TokenHandle(value, null, null, connectorAuthGate(authEnabled));
    }

    /**
     * A provider that answers each request with the next of its outcomes, a token value or an exception, counts the
     * requests, and records the handles it issued and the ones it was asked to invalidate. {@code invalidate} returns
     * {@link #invalidates}, true unless a test changes it.
     */
    public static final class FakeAuthorizationProvider implements AuthorizationProvider {
        public final List<TokenHandle> issued = new CopyOnWriteArrayList<>();
        public final List<TokenHandle> invalidated = new CopyOnWriteArrayList<>();
        public final AtomicInteger requests = new AtomicInteger();
        public volatile boolean invalidates = true;
        /** Thrown by {@link #invalidate} when set, after the handle is recorded. */
        public volatile RuntimeException invalidateFailure;
        private final Queue<Object> outcomes;
        private final BooleanSupplier authEnabled;

        /** Handles the connector auth flag reads as {@code authEnabled}; each outcome is a token value or an exception. */
        public FakeAuthorizationProvider(BooleanSupplier authEnabled, Object... outcomes) {
            this.authEnabled = authEnabled;
            this.outcomes = new ConcurrentLinkedQueue<>(List.of(outcomes));
        }

        /** Handles of an enabled flag. */
        public FakeAuthorizationProvider(Object... outcomes) {
            this(() -> true, outcomes);
        }

        @Override
        public void authorizationValue(ActionListener<TokenHandle> listener) {
            requests.incrementAndGet();
            Object outcome = outcomes.remove();
            if (outcome instanceof Exception e) {
                listener.onFailure(e);
                return;
            }
            TokenHandle handle = handle((String) outcome, authEnabled);
            issued.add(handle);
            listener.onResponse(handle);
        }

        @Override
        public boolean invalidate(TokenHandle handle) {
            invalidated.add(handle);
            if (invalidateFailure != null) {
                throw invalidateFailure;
            }
            return invalidates;
        }
    }

    /** A thread pool whose {@code opensearch_ml_predict_remote} pool has one thread and a queue of one. */
    public static ThreadPool testThreadPool() {
        return new TestThreadPool(
            "oauth2-tests",
            new FixedExecutorBuilder(Settings.EMPTY, RETRY_EXECUTOR, 1, 1, "thread_pool.ml_commons." + RETRY_EXECUTOR)
        );
    }

    /** The lines {@code logger} writes while {@code action} runs, each as its level, a space and the formatted message. */
    public static List<String> logged(Class<?> logger, CheckedRunnable<Exception> action) throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        try (MockLogAppender appender = MockLogAppender.createForLoggers(LogManager.getLogger(logger))) {
            appender.addExpectation(new MockLogAppender.LoggingExpectation() {
                @Override
                public void match(LogEvent event) {
                    lines.add(event.getLevel() + " " + event.getMessage().getFormattedMessage());
                }

                @Override
                public void assertMatched() {}
            });
            action.run();
        }
        return lines;
    }

    /** {@code line} without its latency, which varies, for comparing whole lines. */
    public static String withoutLatency(String line) {
        return LATENCY.matcher(line).replaceAll("latency_ms=?");
    }

    private static final Pattern LATENCY = Pattern.compile("latency_ms=\\d+");
}
