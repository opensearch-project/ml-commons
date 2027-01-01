/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.opensearch.ml.common.connector.Connector;

/**
 * Keeps the secrets a remote request carried out of what its response sends back to the caller or to the log: the
 * connector's decrypted credential values and the request's {@code Authorization} value (a bearer token, for one),
 * in the forms a remote service echoes them: as sent, URL-encoded, or as their SHA-256 digest in hex or Base64.
 * A relayed error body is also cut at {@link #MAX_RELAYED_BODY_LENGTH} characters.
 */
public final class RemoteErrorRedactor {
    public static final String REDACTED = "[REDACTED]";
    /** Shorter values are not redacted: they are too likely to be ordinary words of an error message. */
    public static final int MIN_SECRET_LENGTH = 8;
    public static final int MAX_RELAYED_BODY_LENGTH = 4096;
    public static final RemoteErrorRedactor NONE = new RemoteErrorRedactor(List.of());

    private static final String AUTHORIZATION = "Authorization";

    /** Every form of every secret, longest first, so a form that contains another leaves no tail behind. */
    private final List<String> forms;

    /**
     * @param connector the connector of the request, whose decrypted credential values are secrets; may be null
     * @param requestHeaders the headers sent, whose {@code Authorization} value is a secret; may be null
     */
    public static RemoteErrorRedactor of(Connector connector, Map<String, String> requestHeaders) {
        Set<String> secrets = new HashSet<>();
        if (connector != null && connector.getDecryptedCredential() != null) {
            secrets.addAll(connector.getDecryptedCredential().values());
        }
        if (requestHeaders != null) {
            requestHeaders.forEach((name, value) -> {
                if (AUTHORIZATION.equalsIgnoreCase(name) && value != null) {
                    secrets.add(value);
                    int scheme = value.indexOf(' ');
                    if (scheme > 0) {
                        // The token without its scheme, which is how a service echoes a bearer token it rejected.
                        secrets.add(value.substring(scheme + 1).trim());
                    }
                }
            });
        }
        return new RemoteErrorRedactor(secrets);
    }

    RemoteErrorRedactor(Collection<String> secrets) {
        Set<String> forms = new HashSet<>();
        for (String secret : secrets) {
            if (secret == null || secret.length() < MIN_SECRET_LENGTH) {
                continue;
            }
            forms.add(secret);
            forms.add(URLEncoder.encode(secret, StandardCharsets.UTF_8));
            byte[] digest = sha256(secret);
            String hex = hex(digest);
            forms.add(hex);
            forms.add(hex.toUpperCase(Locale.ROOT));
            forms.add(Base64.getEncoder().withoutPadding().encodeToString(digest));
            forms.add(Base64.getUrlEncoder().withoutPadding().encodeToString(digest));
        }
        List<String> ordered = new ArrayList<>(forms);
        ordered.sort(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
        this.forms = List.copyOf(ordered);
    }

    /** {@code text} with every form of every secret replaced by {@link #REDACTED}. */
    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        for (String form : forms) {
            out = out.replace(form, REDACTED);
        }
        return out;
    }

    /** {@code body} redacted, then cut at {@link #MAX_RELAYED_BODY_LENGTH} characters. */
    public String relay(String body) {
        if (body == null) {
            return null;
        }
        String redacted = redact(body);
        if (redacted.length() <= MAX_RELAYED_BODY_LENGTH) {
            return redacted;
        }
        return redacted.substring(0, MAX_RELAYED_BODY_LENGTH)
            + "... ["
            + (redacted.length() - MAX_RELAYED_BODY_LENGTH)
            + " more characters not relayed]";
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }
}
