/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.model.FinishReasonKind;

/**
 * Retry, hint and status follow from the provider's classification alone; which reason maps to which kind
 * is tested with each model provider.
 */
public class EmptyModelResponseExceptionTest {

    @Test
    public void testNormalStopAndMalformedReplyAreRetryable() {
        // An intermittent empty reply after a normal stop, or a badly formed reply: a second sample usually works.
        assertTrue(new EmptyModelResponseException("P", "stop", FinishReasonKind.NORMAL).isRetryable());
        assertTrue(new EmptyModelResponseException("P", "malformed_tool_use", FinishReasonKind.MALFORMED).isRetryable());
    }

    @Test
    public void testOtherKindsAreNotRetryable() {
        // The same request would hit the same limit or filter again, and an unknown reason isn't known to recover.
        for (FinishReasonKind kind : new FinishReasonKind[] {
            FinishReasonKind.TOKEN_LIMIT,
            FinishReasonKind.CONTEXT_WINDOW,
            FinishReasonKind.BLOCKED,
            FinishReasonKind.UNKNOWN }) {
            assertFalse(kind.name(), new EmptyModelResponseException("P", "reason", kind).isRetryable());
        }
    }

    @Test
    public void testNullKindIsUnknown() {
        EmptyModelResponseException e = new EmptyModelResponseException("P", "stop", null);
        assertEquals(FinishReasonKind.UNKNOWN, e.getFinishReasonKind());
        assertFalse(e.isRetryable());
        assertEquals(RestStatus.BAD_GATEWAY, e.status());
    }

    @Test
    public void testMessageExplainsAContextWindowOverflow() {
        String message = new EmptyModelResponseException("P", "model_context_window_exceeded", FinishReasonKind.CONTEXT_WINDOW)
            .getMessage();
        assertTrue(message.contains("shorten the conversation"));
        assertFalse(message.contains("increase max_tokens"));
    }

    @Test
    public void testMessageNamesTheFinishReasonAndExplainsATokenLimit() {
        String message = new EmptyModelResponseException("P", "length", FinishReasonKind.TOKEN_LIMIT).getMessage();
        assertTrue(message.startsWith("The model returned an empty response (no text and no tool calls), finish reason: length."));
        assertTrue(message.contains("increase max_tokens"));
    }

    @Test
    public void testMessageExplainsABlockedOutput() {
        assertTrue(
            new EmptyModelResponseException("P", "SAFETY", FinishReasonKind.BLOCKED).getMessage().contains("content filter or guardrail")
        );
    }

    @Test
    public void testNoHintForANormalMalformedOrUnknownReason() {
        for (FinishReasonKind kind : new FinishReasonKind[] {
            FinishReasonKind.NORMAL,
            FinishReasonKind.MALFORMED,
            FinishReasonKind.UNKNOWN }) {
            assertEquals(
                kind.name(),
                "The model returned an empty response (no text and no tool calls), finish reason: x.",
                new EmptyModelResponseException("P", "x", kind).getMessage()
            );
        }
    }

    @Test
    public void testMessageWithoutAFinishReason() {
        assertEquals(
            "The model returned an empty response (no text and no tool calls).",
            new EmptyModelResponseException("P", null, FinishReasonKind.NORMAL).getMessage()
        );
    }

    @Test
    public void testIsABadGatewayCarryingProviderReasonAndKind() {
        EmptyModelResponseException e = new EmptyModelResponseException(
            "OpenaiV1ChatCompletionsModelProvider",
            "stop",
            FinishReasonKind.NORMAL
        );
        assertEquals(RestStatus.BAD_GATEWAY, e.status());
        assertEquals("OpenaiV1ChatCompletionsModelProvider", e.getProvider());
        assertEquals("stop", e.getFinishReason());
        assertEquals(FinishReasonKind.NORMAL, e.getFinishReasonKind());
    }

    @Test
    public void testIsABadRequestWhenTheRequestMustChange() {
        // A token limit, a full context window or a block recur on the same request, so the client has to change it.
        for (FinishReasonKind kind : new FinishReasonKind[] {
            FinishReasonKind.TOKEN_LIMIT,
            FinishReasonKind.CONTEXT_WINDOW,
            FinishReasonKind.BLOCKED }) {
            assertEquals(kind.name(), RestStatus.BAD_REQUEST, new EmptyModelResponseException("P", "x", kind).status());
        }
        for (FinishReasonKind kind : new FinishReasonKind[] {
            FinishReasonKind.NORMAL,
            FinishReasonKind.MALFORMED,
            FinishReasonKind.UNKNOWN }) {
            assertEquals(kind.name(), RestStatus.BAD_GATEWAY, new EmptyModelResponseException("P", "x", kind).status());
        }
    }
}
