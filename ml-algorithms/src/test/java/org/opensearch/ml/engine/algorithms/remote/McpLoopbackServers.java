/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Loopback HTTP servers for the MCP executor tests: one that answers every request a fixed way, and a target that counts hits. */
final class McpLoopbackServers implements AutoCloseable {

    /** IPv4 loopback, so the URLs need no brackets. */
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress() instanceof java.net.Inet4Address
        ? InetAddress.getLoopbackAddress()
        : ipv4Loopback();

    private static InetAddress ipv4Loopback() {
        try {
            return InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Where requests must not arrive. Answers 500 so a request that does arrive also fails the call. */
    final HttpServer target;
    final AtomicInteger targetHits = new AtomicInteger();
    /** The connector's MCP server. */
    final HttpServer server;
    /** Requests that reached the MCP server, so a test can tell a refused redirect from a request never sent. */
    final AtomicInteger serverHits = new AtomicInteger();
    /** "METHOD path" of each request that reached the MCP server, in order. */
    final List<String> serverRequests = new CopyOnWriteArrayList<>();

    private McpLoopbackServers(HttpServer target, HttpServer server) {
        this.target = target;
        this.server = server;
    }

    interface Responder {
        void respond(HttpExchange exchange, String targetUrl) throws IOException;
    }

    static McpLoopbackServers start(Responder responder) throws IOException {
        HttpServer target = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        HttpServer server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
        McpLoopbackServers servers = new McpLoopbackServers(target, server);
        target.createContext("/", exchange -> {
            servers.targetHits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        String targetUrl = url(target);
        server.createContext("/", exchange -> {
            servers.serverHits.incrementAndGet();
            servers.serverRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            exchange.getRequestBody().readAllBytes();
            responder.respond(exchange, targetUrl);
            exchange.close();
        });
        target.start();
        server.start();
        return servers;
    }

    /** A 307 to the same path on the target. */
    static Responder redirectToTarget() {
        return (exchange, targetUrl) -> {
            exchange.getResponseHeaders().add("Location", targetUrl + exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(307, -1);
        };
    }

    static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    String serverUrl() {
        return url(server);
    }

    private static String url(HttpServer httpServer) {
        InetSocketAddress address = httpServer.getAddress();
        return "http://" + address.getAddress().getHostAddress() + ":" + address.getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        target.stop(0);
    }
}
