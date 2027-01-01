/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.utils.error;

import java.util.HashMap;
import java.util.Map;

import org.opensearch.core.rest.RestStatus;
import org.opensearch.transport.ActionTransportException;

import lombok.Getter;
import lombok.SneakyThrows;
import tools.jackson.databind.ObjectMapper;

/** Error Message. */
public class ErrorMessage {

    /** Standard HTTP reason phrases for the 4xx statuses other than 400. */
    private static final Map<Integer, String> CLIENT_ERROR_REASONS = Map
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

    protected Throwable exception;

    @Getter
    private final int status;

    @Getter
    private final String type;

    @Getter
    private final String reason;

    @Getter
    private final String details;

    /** Error Message Constructor. */
    public ErrorMessage(Throwable exception, int status) {
        this.exception = exception;
        this.status = status;

        this.type = fetchType();
        this.reason = fetchReason();
        this.details = fetchDetails();
    }

    private String fetchType() {
        return exception == null ? "Unknown Exception" : exception.getClass().getSimpleName();
    }

    protected String fetchReason() {
        if (status == RestStatus.BAD_REQUEST.getStatus()) {
            return "Invalid Request";
        }
        if (status > RestStatus.BAD_REQUEST.getStatus() && status < RestStatus.INTERNAL_SERVER_ERROR.getStatus()) {
            return CLIENT_ERROR_REASONS.getOrDefault(status, "Client Error");
        }
        return "System Error";
    }

    protected String fetchDetails() {
        if (exception == null) {
            return "No Exception Details";
        }

        final String msg;
        // Prevent the method from exposing internal information such as internal ip address etc. that is a security concern.
        if (hasInternalInformation(exception)) {
            msg = decorateMessage(exception);
        } else {
            msg = exception.getLocalizedMessage();
        }

        return emptyStringIfNull(msg);
    }

    private String emptyStringIfNull(String str) {
        return str != null ? str : "";
    }

    private Boolean hasInternalInformation(Throwable t) {
        if (t instanceof ActionTransportException) {
            return true;
        }
        return false;
    }

    private String decorateMessage(Throwable t) {
        if (t instanceof ActionTransportException) {
            String regexIPv4 = "\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(:\\d{1,5})?";
            String regexIPv6 = "\\[?((?:[\\da-fA-F]{0,4}:[\\da-fA-F]{0,4}){2,7})(?:[\\/\\\\%](\\d{1,3}))?\\]?(:\\d{1,5})?";
            return emptyStringIfNull(t.getLocalizedMessage()).replaceAll(regexIPv4, "x.x.x.x:x").replaceAll(regexIPv6, "x.x.x.x.x.x:x");
        }
        return "";
    }

    @SneakyThrows
    @Override
    public String toString() {
        ObjectMapper objectMapper = new ObjectMapper();
        Map<String, Object> errorContent = new HashMap<>();
        errorContent.put("type", type);
        errorContent.put("reason", reason);
        errorContent.put("details", details);
        Map<String, Object> errMessage = new HashMap<>();
        errMessage.put("status", status);
        errMessage.put("error", errorContent);

        return objectMapper.writeValueAsString(errMessage);
    }
}
