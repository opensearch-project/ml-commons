/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.model;

/**
 * What a provider's finish reason means for an empty reply. Each model provider maps its own reason strings
 * to one of these (see {@link ModelProvider#classifyFinishReason}), so the agent can decide on a retry, the
 * error hint and the HTTP status without knowing any provider's vocabulary.
 */
public enum FinishReasonKind {
    /** A normal stop, or no reason given: an empty reply here is intermittent, and a second attempt usually works. */
    NORMAL,
    /** The output token limit was reached before any text. */
    TOKEN_LIMIT,
    /** The input already fills the model's context window. */
    CONTEXT_WINDOW,
    /** A content filter, guardrail or refusal blocked the request or the output. */
    BLOCKED,
    /** The model produced a badly formed reply, such as a malformed tool call; a second attempt usually works. */
    MALFORMED,
    /** A reason the provider doesn't recognize. */
    UNKNOWN
}
