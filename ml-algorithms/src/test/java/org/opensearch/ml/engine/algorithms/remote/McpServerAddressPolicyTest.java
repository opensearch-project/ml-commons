/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.opensearch.ml.common.httpclient.ConnectorAddressValidator;
import org.opensearch.ml.engine.MLStaticMockBase;

import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.common.McpTransportContext;

public class McpServerAddressPolicyTest extends MLStaticMockBase {

    /** TEST-NET-3 (RFC 5737): a public address as far as the validator is concerned, and never resolved. */
    static final String PUBLIC_IP_URL = "https://203.0.113.10";

    private Supplier<ConnectorAddressValidator> original;

    @Before
    public void saveSupplier() {
        original = McpServerAddressPolicy.validatorSupplier();
        McpServerAddressPolicy.setValidatorSupplier(() -> ConnectorAddressValidator.DEFAULT);
    }

    @After
    public void restoreSupplier() {
        McpServerAddressPolicy.setValidatorSupplier(original);
    }

    @Test
    public void defaultSupplier_refusesPrivateAddresses() {
        assertSame(ConnectorAddressValidator.DEFAULT, original.get());
    }

    @Test
    public void validateServerUrl_publicAddress_passes() {
        assertEquals(URI.create(PUBLIC_IP_URL), McpServerAddressPolicy.validateServerUrl(PUBLIC_IP_URL));
    }

    @Test
    public void validateServerUrl_privateIpLiteral_refused() {
        for (String url : List.of("http://10.0.0.5", "http://127.0.0.1:9200", "https://192.168.1.10/mcp")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> McpServerAddressPolicy.validateServerUrl(url));
            assertTrue(url + ": " + e.getMessage(), e.getMessage().contains("private ip address"));
        }
    }

    @Test
    public void validateServerUrl_metadataAddress_refusedEvenWithPrivateIpEnabled() {
        McpServerAddressPolicy.setValidatorSupplier(() -> new ConnectorAddressValidator(true, null, null));
        IllegalArgumentException e = assertThrows(
            IllegalArgumentException.class,
            () -> McpServerAddressPolicy.validateServerUrl("http://169.254.169.254/latest")
        );
        assertTrue(e.getMessage(), e.getMessage().contains("restricted ip address"));
    }

    @Test
    public void validateServerUrl_ipv4MappedIpv6Literal_refused() {
        for (String url : List.of("http://[::ffff:10.0.0.5]", "http://[::ffff:127.0.0.1]:8080/mcp", "http://[0:0:0:0:0:ffff:a00:5]")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> McpServerAddressPolicy.validateServerUrl(url));
            assertTrue(url + ": " + e.getMessage(), e.getMessage().contains("private ip address"));
        }
    }

    @Test
    public void validateServerUrl_hostnameResolvingToPrivateAddress_refused() throws Exception {
        InetAddress privateV4 = InetAddress.getByAddress("mcp.example.com", new byte[] { 10, 0, 0, 5 });
        assertHostnameRefused(privateV4);
    }

    @Test
    public void validateServerUrl_hostnameResolvingToIpv4MappedAddress_refused() throws Exception {
        // A resolved AAAA record keeps the mapped bytes in an Inet6Address, unlike a parsed literal.
        byte[] mapped = { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 10, 0, 0, 5 };
        InetAddress privateMapped = Inet6Address.getByAddress("mcp.example.com", mapped, -1);
        assertTrue(privateMapped instanceof Inet6Address);
        assertHostnameRefused(privateMapped);
    }

    @Test
    public void validateServerUrl_hostnameResolvingToPublicAddress_passes() throws Exception {
        InetAddress publicV4 = InetAddress.getByAddress("mcp.example.com", new byte[] { (byte) 203, 0, 113, 10 });
        try (MockedStatic<InetAddress> dns = mockStatic(InetAddress.class)) {
            stubDns(dns, publicV4);
            McpServerAddressPolicy.validateServerUrl("https://mcp.example.com/mcp");
        }
    }

    private void assertHostnameRefused(InetAddress resolved) {
        try (MockedStatic<InetAddress> dns = mockStatic(InetAddress.class)) {
            stubDns(dns, resolved);
            IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> McpServerAddressPolicy.validateServerUrl("https://mcp.example.com/mcp")
            );
            assertTrue(e.getMessage(), e.getMessage().contains("private ip address"));
        }
    }

    /**
     * Makes {@code mcp.example.com} resolve to {@code resolved} on this thread. Every other static method of the mock
     * returns null unless stubbed, so the validator's own {@code getByAddress} calls go to the real method.
     */
    static void stubDns(MockedStatic<InetAddress> dns, InetAddress resolved) {
        dns.when(() -> InetAddress.getByAddress(any(byte[].class))).thenCallRealMethod();
        dns.when(() -> InetAddress.getByAddress(any(), any(byte[].class))).thenCallRealMethod();
        dns.when(() -> InetAddress.getAllByName("mcp.example.com")).thenReturn(new InetAddress[] { resolved });
    }

    @Test
    public void validateServerUrl_unresolvableHost_refused() {
        try (MockedStatic<InetAddress> dns = mockStatic(InetAddress.class)) {
            dns.when(() -> InetAddress.getAllByName(anyString())).thenThrow(new java.net.UnknownHostException("nope"));
            IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> McpServerAddressPolicy.validateServerUrl("https://mcp.example.com")
            );
            assertTrue(e.getMessage(), e.getMessage().contains("could not be resolved"));
        }
    }

    @Test
    public void validateServerUrl_malformedOrHostless_refused() {
        for (String url : new String[] { null, "not a url", "/relative/path", "mailto:someone@example.com" }) {
            assertThrows(String.valueOf(url), IllegalArgumentException.class, () -> McpServerAddressPolicy.validateServerUrl(url));
        }
    }

    @Test
    public void validateServerUrl_usesCurrentSupplier() {
        // Cluster settings change the validator the supplier returns; each check must ask again.
        AtomicReference<ConnectorAddressValidator> current = new AtomicReference<>(new ConnectorAddressValidator(true, null, null));
        McpServerAddressPolicy.setValidatorSupplier(current::get);
        McpServerAddressPolicy.validateServerUrl("http://10.0.0.5");

        current.set(ConnectorAddressValidator.DEFAULT);
        assertThrows(IllegalArgumentException.class, () -> McpServerAddressPolicy.validateServerUrl("http://10.0.0.5"));
    }

    @Test
    public void validateServerUrl_trustedPrivateEndpointRegexApplies() {
        McpServerAddressPolicy
            .setValidatorSupplier(
                () -> new ConnectorAddressValidator(true, List.of(Pattern.compile("^http://10\\.0\\.0\\.5:8080$")), null)
            );
        McpServerAddressPolicy.validateServerUrl("http://10.0.0.5:8080");
        assertThrows(IllegalArgumentException.class, () -> McpServerAddressPolicy.validateServerUrl("http://10.0.0.6:8080"));
    }

    @Test
    public void requestGuard_trustedPrivateEndpointRegex_matchesServerUrlNotRequestPath() {
        // The pattern names the connector URL only; requests to paths under it must still pass.
        McpServerAddressPolicy
            .setValidatorSupplier(
                () -> new ConnectorAddressValidator(true, List.of(Pattern.compile("^http://10\\.0\\.0\\.5:8080$")), null)
            );
        URI server = McpServerAddressPolicy.validateServerUrl("http://10.0.0.5:8080");
        McpSyncHttpClientRequestCustomizer guard = McpServerAddressPolicy.requestGuard(server);
        guard.customize(HttpRequest.newBuilder(), "POST", URI.create("http://10.0.0.5:8080/mcp"), "{}", McpTransportContext.EMPTY);
        guard
            .customize(
                HttpRequest.newBuilder(),
                "POST",
                URI.create("http://10.0.0.5:8080/message?sessionId=abc"),
                "{}",
                McpTransportContext.EMPTY
            );
    }

    @Test
    public void validateEndpoint_pathOnServer_passes() {
        URI server = URI.create("https://203.0.113.10/base/");
        for (String endpoint : new String[] { null, "", "/mcp", "/mcp/", "mcp", "/_plugins/_ml/mcp", "https://203.0.113.10:443/mcp" }) {
            McpServerAddressPolicy.validateEndpoint(server, endpoint);
        }
    }

    @Test
    public void validateEndpoint_otherOrigin_refused() {
        URI server = URI.create(PUBLIC_IP_URL);
        for (String endpoint : List
            .of("//203.0.113.11/mcp", "https://example.com/mcp", "http://203.0.113.10/mcp", "//203.0.113.10:8443/sse")) {
            IllegalArgumentException e = assertThrows(
                endpoint,
                IllegalArgumentException.class,
                () -> McpServerAddressPolicy.validateEndpoint(server, endpoint)
            );
            assertTrue(e.getMessage(), e.getMessage().contains("not on the connector's MCP server"));
        }
        assertThrows(IllegalArgumentException.class, () -> McpServerAddressPolicy.validateEndpoint(server, "/a b"));
    }

    @Test
    public void requestGuard_sameOrigin_passes() {
        McpSyncHttpClientRequestCustomizer guard = McpServerAddressPolicy.requestGuard(URI.create("HTTPS://203.0.113.10"));
        guard.customize(HttpRequest.newBuilder(), "POST", URI.create("https://203.0.113.10:443/mcp/"), "{}", McpTransportContext.EMPTY);
        guard.customize(HttpRequest.newBuilder(), "GET", URI.create("https://203.0.113.10/sse"), null, McpTransportContext.EMPTY);
    }

    @Test
    public void requestGuard_otherOrigin_refused() {
        McpSyncHttpClientRequestCustomizer guard = McpServerAddressPolicy.requestGuard(URI.create(PUBLIC_IP_URL));
        for (String target : List
            .of("https://203.0.113.11/mcp", "https://203.0.113.10:8443/mcp", "http://203.0.113.10:443/mcp", "https://example.com/mcp")) {
            IllegalArgumentException e = assertThrows(
                target,
                IllegalArgumentException.class,
                () -> guard.customize(HttpRequest.newBuilder(), "POST", URI.create(target), "{}", McpTransportContext.EMPTY)
            );
            assertTrue(e.getMessage(), e.getMessage().contains("not addressed to the connector's MCP server"));
        }
    }

    @Test
    public void requestGuard_revalidatesEveryRequest() {
        // The host passed when the client was built; the settings now refuse it.
        AtomicReference<ConnectorAddressValidator> current = new AtomicReference<>(new ConnectorAddressValidator(true, null, null));
        McpServerAddressPolicy.setValidatorSupplier(current::get);
        URI server = McpServerAddressPolicy.validateServerUrl("http://10.0.0.5:8080");
        McpSyncHttpClientRequestCustomizer guard = McpServerAddressPolicy.requestGuard(server);
        guard.customize(HttpRequest.newBuilder(), "POST", URI.create("http://10.0.0.5:8080/mcp"), "{}", McpTransportContext.EMPTY);

        current.set(ConnectorAddressValidator.DEFAULT);
        assertThrows(
            IllegalArgumentException.class,
            () -> guard.customize(HttpRequest.newBuilder(), "POST", URI.create("http://10.0.0.5:8080/mcp"), "{}", McpTransportContext.EMPTY)
        );
    }
}
