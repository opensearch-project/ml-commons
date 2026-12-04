/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.model;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

import org.junit.Test;

/**
 * The finish-reason mapping in ModelProvider, which every provider uses unless it overrides classifyFinishReason.
 */
public class ModelProviderFinishReasonTest {

    private final ModelProvider provider = mock(ModelProvider.class, CALLS_REAL_METHODS);

    @Test
    public void testNoReasonOrANormalStopIsNormal() {
        for (String reason : new String[] { null, "", " ", "stop", "STOP", "end_turn", "stop_sequence", "FINISH_REASON_UNSPECIFIED" }) {
            assertEquals(String.valueOf(reason), FinishReasonKind.NORMAL, provider.classifyFinishReason(reason));
        }
    }

    @Test
    public void testCommonReasons() {
        for (String reason : new String[] { "length", "max_tokens", "MAX_TOKENS" }) {
            assertEquals(reason, FinishReasonKind.TOKEN_LIMIT, provider.classifyFinishReason(reason));
        }
        assertEquals(FinishReasonKind.CONTEXT_WINDOW, provider.classifyFinishReason("model_context_window_exceeded"));
        for (String reason : new String[] { "content_filter", "content_filtered", "guardrail_intervened", "refusal", "SAFETY" }) {
            assertEquals(reason, FinishReasonKind.BLOCKED, provider.classifyFinishReason(reason));
        }
        for (String reason : new String[] { "malformed_model_output", "malformed_tool_use", "MALFORMED_FUNCTION_CALL", "OTHER" }) {
            assertEquals(reason, FinishReasonKind.MALFORMED, provider.classifyFinishReason(reason));
        }
    }

    @Test
    public void testUnrecognizedReasonIsUnknown() {
        for (String reason : new String[] { "LANGUAGE", "tool_use", "something_new" }) {
            assertEquals(reason, FinishReasonKind.UNKNOWN, provider.classifyFinishReason(reason));
        }
    }
}
