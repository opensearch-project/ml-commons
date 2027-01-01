/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.opensearch.ml.common.connector.ConnectorAction.ActionType.PREDICT;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.Test;
import org.opensearch.core.action.ActionListener;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.HttpConnector;

public class RemoteErrorRedactorTests {
    // Long enough to be redacted, with characters that URL-encoding changes.
    private static final String SECRET = "tok/en+val=ue123";

    @Test
    public void redact_replacesEveryFormOfASecret() throws Exception {
        RemoteErrorRedactor redactor = new RemoteErrorRedactor(List.of(SECRET));
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(SECRET.getBytes(StandardCharsets.UTF_8));
        String hex = HexFormat.of().formatHex(digest);

        assertEquals("as sent [REDACTED].", redactor.redact("as sent " + SECRET + "."));
        assertEquals("encoded [REDACTED].", redactor.redact("encoded " + URLEncoder.encode(SECRET, StandardCharsets.UTF_8) + "."));
        assertEquals("hex [REDACTED] [REDACTED].", redactor.redact("hex " + hex + " " + hex.toUpperCase(Locale.ROOT) + "."));
        assertEquals(
            "base64 [REDACTED]= [REDACTED].",
            redactor
                .redact(
                    "base64 "
                        + Base64.getEncoder().encodeToString(digest)
                        + " "
                        + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
                        + "."
                )
        );
    }

    @Test
    public void redact_leavesShortValuesAndOtherTextAlone() {
        RemoteErrorRedactor redactor = new RemoteErrorRedactor(Arrays.asList("short", null, "long-enough-value"));
        assertEquals("short stays, [REDACTED] goes", redactor.redact("short stays, long-enough-value goes"));
        assertNull(redactor.redact(null));
        assertEquals("", redactor.redact(""));
        assertEquals("nothing to do", RemoteErrorRedactor.NONE.redact("nothing to do"));
    }

    @Test
    public void of_takesTheCredentialValuesAndTheAuthorizationValue_notOtherHeaders() {
        HttpConnector connector = HttpConnector
            .builder()
            .name("c")
            .version("1")
            .protocol("http")
            .actions(List.of(ConnectorAction.builder().actionType(PREDICT).method("POST").url("https://api.example/v1").build()))
            .credential(Map.of("api_key", "credential-value-1"))
            .build();
        connector
            .decrypt(PREDICT.name(), (values, tenantId, listener) -> listener.onResponse(values), null, ActionListener.wrap(ok -> {}, e -> {
                throw new AssertionError(e);
            }));
        RemoteErrorRedactor redactor = RemoteErrorRedactor
            .of(connector, Map.of("Authorization", "Bearer bearer-token-1", "Content-Type", "application/json"));

        assertEquals(
            "[REDACTED] [REDACTED] [REDACTED] application/json",
            redactor.redact("credential-value-1 Bearer bearer-token-1 bearer-token-1 application/json")
        );
        assertEquals("as is", RemoteErrorRedactor.of(null, null).redact("as is"));
    }

    @Test
    public void relay_redactsThenCutsTheBody() {
        RemoteErrorRedactor redactor = new RemoteErrorRedactor(List.of("secret-at-the-cut"));
        String body = "a".repeat(4090) + "secret-at-the-cut" + "b".repeat(1000);

        String relayed = redactor.relay(body);

        assertFalse(relayed, relayed.contains("secret-at"));
        assertEquals("a".repeat(4090) + "[REDAC" + "... [1004 more characters not relayed]", relayed);
        assertEquals("short body", redactor.relay("short body"));
        assertEquals(
            "x".repeat(RemoteErrorRedactor.MAX_RELAYED_BODY_LENGTH),
            redactor.relay("x".repeat(RemoteErrorRedactor.MAX_RELAYED_BODY_LENGTH))
        );
        assertTrue(
            redactor.relay("x".repeat(RemoteErrorRedactor.MAX_RELAYED_BODY_LENGTH + 1)).endsWith("... [1 more characters not relayed]")
        );
        assertNull(redactor.relay(null));
    }
}
