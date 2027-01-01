/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.utils.error;

import static org.junit.Assert.*;
import static org.junit.Assert.assertEquals;
import static org.opensearch.core.rest.RestStatus.BAD_REQUEST;
import static org.opensearch.core.rest.RestStatus.SERVICE_UNAVAILABLE;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;

import org.junit.Test;
import org.opensearch.core.common.transport.TransportAddress;
import org.opensearch.transport.ActionTransportException;

public class ErrorMessageTests {

    @Test
    public void fetchReason() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("illegal state"), SERVICE_UNAVAILABLE.getStatus());

        assertEquals(errorMessage.fetchReason(), "System Error");
    }

    @Test
    public void fetchReason_badRequestIsInvalidRequest() {
        assertEquals("Invalid Request", new ErrorMessage(new IllegalArgumentException("bad"), 400).getReason());
    }

    @Test
    public void fetchReason_otherClientErrorsUseStandardReasonPhrases() {
        Map<Integer, String> expectedReasons = Map
            .ofEntries(
                Map.entry(401, "Unauthorized"),
                Map.entry(402, "Payment Required"),
                Map.entry(403, "Forbidden"),
                Map.entry(404, "Not Found"),
                Map.entry(405, "Method Not Allowed"),
                Map.entry(406, "Not Acceptable"),
                Map.entry(407, "Proxy Authentication Required"),
                Map.entry(408, "Request Timeout"),
                Map.entry(409, "Conflict"),
                Map.entry(410, "Gone"),
                Map.entry(411, "Length Required"),
                Map.entry(412, "Precondition Failed"),
                Map.entry(413, "Request Entity Too Large"),
                Map.entry(414, "Request-URI Too Long"),
                Map.entry(415, "Unsupported Media Type"),
                Map.entry(416, "Requested Range Not Satisfiable"),
                Map.entry(417, "Expectation Failed"),
                Map.entry(421, "Misdirected Request"),
                Map.entry(422, "Unprocessable Entity"),
                Map.entry(423, "Locked"),
                Map.entry(424, "Failed Dependency"),
                Map.entry(429, "Too Many Requests")
            );

        expectedReasons
            .forEach(
                (status, reason) -> assertEquals(
                    "status " + status,
                    reason,
                    new ErrorMessage(new IllegalStateException("x"), status).getReason()
                )
            );
    }

    @Test
    public void fetchReason_unknownClientErrorFallsBackToClientError() {
        assertEquals("Client Error", new ErrorMessage(new IllegalStateException("x"), 499).getReason());
    }

    @Test
    public void fetchReason_serverErrorsStaySystemError() {
        assertEquals("System Error", new ErrorMessage(new IllegalStateException("x"), 500).getReason());
        assertEquals("System Error", new ErrorMessage(new IllegalStateException("x"), 502).getReason());
        assertEquals("System Error", new ErrorMessage(new IllegalStateException("x"), 503).getReason());
    }

    @Test
    public void toString_notFoundUsesNotFoundReason() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("missing"), 404);
        assertEquals(
            "{\"error\":{\"reason\":\"Not Found\",\"details\":\"missing\",\"type\":\"IllegalStateException\"},\"status\":404}",
            errorMessage.toString()
        );
    }

    @Test
    public void fetchDetails() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("illegal state"), SERVICE_UNAVAILABLE.getStatus());

        assertEquals(errorMessage.fetchDetails(), "illegal state");
    }

    @Test
    public void fetchDetailsWithPrivateIPv4() throws UnknownHostException {
        InetAddress ipAddress = InetAddress.getByName("192.168.1.1");
        Throwable throwable = new ActionTransportException(
            "node 1",
            new TransportAddress(ipAddress, 9300),
            null,
            "Node not connected",
            null
        );
        ErrorMessage errorMessage = new ErrorMessage(throwable, SERVICE_UNAVAILABLE.getStatus());

        assertEquals(throwable.getLocalizedMessage(), "[node 1][192.168.1.1:9300] Node not connected");
        assertEquals(errorMessage.fetchDetails(), "[node 1][x.x.x.x:x] Node not connected");
    }

    @Test
    public void fetchDetailsWithPrivateIPv6_0() throws UnknownHostException {
        InetAddress ipAddress = InetAddress.getByName("0:0:0:0:0:0:0:1");
        Throwable throwable = new ActionTransportException(
            "node 1",
            new TransportAddress(ipAddress, 9300),
            null,
            "Node not connected",
            null
        );
        ErrorMessage errorMessage = new ErrorMessage(throwable, SERVICE_UNAVAILABLE.getStatus());

        assertEquals(throwable.getLocalizedMessage(), "[node 1][[::1]:9300] Node not connected");
        assertEquals(errorMessage.fetchDetails(), "[node 1][x.x.x.x.x.x:x] Node not connected");
    }

    @Test
    public void fetchDetailsWithPrivateIPv6_1() throws UnknownHostException {
        InetAddress ipAddress = InetAddress.getByName("::1");
        Throwable throwable = new ActionTransportException(
            "node 1",
            new TransportAddress(ipAddress, 9300),
            null,
            "Node not connected",
            null
        );
        ErrorMessage errorMessage = new ErrorMessage(throwable, SERVICE_UNAVAILABLE.getStatus());

        assertEquals(throwable.getLocalizedMessage(), "[node 1][[::1]:9300] Node not connected");
        assertEquals(errorMessage.fetchDetails(), "[node 1][x.x.x.x.x.x:x] Node not connected");
    }

    @Test
    public void fetchDetailsWithPrivateIPv61() throws UnknownHostException {
        InetAddress ipAddress = InetAddress.getByName("1234:0000:F560:0000:0000:07C0:89AB:222D");
        Throwable throwable = new ActionTransportException(
            "node 1",
            new TransportAddress(ipAddress, 9300),
            null,
            "Node not connected",
            null
        );
        ErrorMessage errorMessage = new ErrorMessage(throwable, SERVICE_UNAVAILABLE.getStatus());

        assertEquals(throwable.getLocalizedMessage(), "[node 1][[1234:0:f560::7c0:89ab:222d]:9300] Node not connected");
        assertEquals(errorMessage.fetchDetails(), "[node 1][x.x.x.x.x.x:x] Node not connected");
    }

    @Test
    public void testToString() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("illegal state"), SERVICE_UNAVAILABLE.getStatus());
        assertEquals(
            "{\"error\":{\"reason\":\"System Error\",\"details\":\"illegal state\",\"type\":\"IllegalStateException\"},\"status\":503}",
            errorMessage.toString()
        );
    }

    @Test
    public void testBadRequestToString() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException(), BAD_REQUEST.getStatus());
        assertEquals(
            "{\"error\":{\"reason\":\"Invalid Request\",\"details\":\"\",\"type\":\"IllegalStateException\"},\"status\":400}",
            errorMessage.toString()
        );
    }

    @Test
    public void testToStringWithEmptyErrorMessage() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException(), SERVICE_UNAVAILABLE.getStatus());
        assertEquals(
            "{\"error\":{\"reason\":\"System Error\",\"details\":\"\",\"type\":\"IllegalStateException\"},\"status\":503}",
            errorMessage.toString()
        );
    }

    @Test
    public void getType() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("illegal state"), SERVICE_UNAVAILABLE.getStatus());

        assertEquals(errorMessage.getType(), "IllegalStateException");
    }

    @Test
    public void getReason() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("illegal state"), SERVICE_UNAVAILABLE.getStatus());

        assertEquals(errorMessage.getReason(), "System Error");
    }

    @Test
    public void getDetails() {
        ErrorMessage errorMessage = new ErrorMessage(new IllegalStateException("illegal state"), SERVICE_UNAVAILABLE.getStatus());

        assertEquals(errorMessage.getDetails(), "illegal state");
    }

    @Test
    public void ConstructNullException() {
        ErrorMessage errorMessage = new ErrorMessage(null, SERVICE_UNAVAILABLE.getStatus());

        assertEquals(errorMessage.getType(), "Unknown Exception");
        assertEquals(errorMessage.getDetails(), "No Exception Details");
    }
}
