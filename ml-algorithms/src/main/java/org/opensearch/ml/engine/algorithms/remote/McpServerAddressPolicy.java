/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

import org.opensearch.ml.common.httpclient.ConnectorAddressValidator;

import com.google.common.annotations.VisibleForTesting;

import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;

/**
 * Applies the connector address settings ({@link ConnectorAddressValidator}) to MCP connectors, which send their
 * requests through the MCP SDK's {@code java.net.http.HttpClient} transports instead of the HTTP clients the other
 * connector executors use.
 *
 * <p>The JDK client resolves the host itself and has no hook to pin the connection to the addresses that were checked,
 * so each request is checked just before it is sent: the host is resolved and every address it resolves to must pass
 * the validator. Both lookups go through the JVM's address cache, but a host whose record changes between the check and
 * the connect can still be reached at the new address.
 */
public final class McpServerAddressPolicy {

    private static volatile Supplier<ConnectorAddressValidator> validatorSupplier = () -> ConnectorAddressValidator.DEFAULT;

    private McpServerAddressPolicy() {}

    /**
     * Sets where the validator comes from, so that MCP connectors follow the current cluster settings. Until this is
     * called, the settings' defaults apply: private addresses are refused.
     */
    public static void setValidatorSupplier(Supplier<ConnectorAddressValidator> supplier) {
        validatorSupplier = Objects.requireNonNull(supplier, "supplier");
    }

    @VisibleForTesting
    static Supplier<ConnectorAddressValidator> validatorSupplier() {
        return validatorSupplier;
    }

    /**
     * Checks the MCP server URL from the connector before a client is built for it.
     *
     * @throws IllegalArgumentException if the URL has no scheme or host, or the host is not allowed or does not resolve
     */
    static URI validateServerUrl(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException | NullPointerException e) {
            throw new IllegalArgumentException("MCP server URL is not a valid URI");
        }
        validate(uri);
        return uri;
    }

    /**
     * Checks that the endpoint parameter ({@code endpoint} or {@code sse_endpoint}) stays on the MCP server. A
     * network-path reference such as {@code //other-host/mcp} resolves to another host, and would otherwise be refused
     * only per request, after the client was built.
     *
     * @throws IllegalArgumentException if the endpoint is not a valid URI reference or names another scheme, host or port
     */
    static void validateEndpoint(URI serverUri, String endpoint) {
        if (endpoint == null || endpoint.isEmpty()) {
            return;
        }
        URI resolved;
        try {
            resolved = serverUri.resolve(new URI(endpoint));
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("MCP endpoint is not a valid URI reference");
        }
        requireSameOrigin(serverUri, resolved, "MCP endpoint is not on the connector's MCP server");
    }

    /**
     * A request customizer that checks every request the transport sends: it must go to the MCP server's own scheme,
     * host and port, and the server URL must still pass the validator, so a changed DNS answer or a changed setting is
     * caught on the next request. The SSE transport posts messages to the URL the server names in its {@code endpoint}
     * event, and a network-path reference there ({@code //other-host/path}) would otherwise send the connector's
     * headers to another host.
     *
     * <p>The validator is given the server URL rather than the request URL, the same string
     * {@link #validateServerUrl} checks, so {@code trusted_connector_private_endpoints_regex} is matched against one
     * URL for the whole session.
     *
     * <p>The check resolves the host, a blocking call on the thread that sends the request; the JVM's address cache
     * answers it until the cached entry expires.
     */
    static McpSyncHttpClientRequestCustomizer requestGuard(URI serverUri) {
        return (builder, method, endpoint, body, context) -> {
            requireSameOrigin(serverUri, endpoint, "MCP request is not addressed to the connector's MCP server");
            validate(serverUri);
        };
    }

    private static void requireSameOrigin(URI serverUri, URI target, String message) {
        if (target == null || target.getScheme() == null || target.getHost() == null || !origin(serverUri).equals(origin(target))) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void validate(URI uri) {
        if (uri.getScheme() == null || uri.getHost() == null) {
            throw new IllegalArgumentException("MCP server URL must have a scheme and a host");
        }
        try {
            validatorSupplier.get().validate(uri.toString(), uri.getScheme(), uri.getHost(), uri.getPort());
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("MCP server host name could not be resolved: " + uri.getHost(), e);
        }
    }

    /** Lower-case scheme and host, and the port with the scheme's default filled in. */
    private static String origin(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        int port = uri.getPort() != -1 ? uri.getPort() : "https".equals(scheme) ? 443 : 80;
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;
    }
}
