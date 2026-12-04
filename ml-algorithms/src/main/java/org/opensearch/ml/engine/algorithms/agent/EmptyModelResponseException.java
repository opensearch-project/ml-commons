/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.agent;

import org.opensearch.OpenSearchStatusException;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.model.FinishReasonKind;

import lombok.Getter;

/**
 * The model returned a well-formed response with no text and no tool calls.
 *
 * Distinct from an unparseable response: the reply is valid, just empty. Whether retrying can help
 * depends on why the model stopped, as classified by the model provider. A transient empty reply (a normal
 * stop with nothing in it, seen intermittently with some models, or a malformed reply) usually succeeds on
 * a second attempt. An empty reply caused by the output token limit or a content filter fails the same way
 * again, so it is reported at once.
 *
 * The status is 400 when the request has to change (a token limit, a full context window, a blocked
 * request or output), and 502 otherwise, since the provider returned an unusable reply.
 */
@Getter
public class EmptyModelResponseException extends OpenSearchStatusException {

    private final String provider;
    /** The finish reason as the provider reported it, or null if it reported none. */
    private final String finishReason;
    private final FinishReasonKind finishReasonKind;

    /**
     * @param provider the model provider's name, for logs
     * @param finishReason the finish reason as the provider reported it; may be null
     * @param finishReasonKind what the provider says the reason means; null is treated as unknown
     */
    public EmptyModelResponseException(String provider, String finishReason, FinishReasonKind finishReasonKind) {
        super(message(finishReason, orUnknown(finishReasonKind)), statusFor(orUnknown(finishReasonKind)));
        this.provider = provider;
        this.finishReason = finishReason;
        this.finishReasonKind = orUnknown(finishReasonKind);
    }

    /** True for a normal stop, no reason or a malformed reply; any other reason would recur on the same request. */
    public boolean isRetryable() {
        return finishReasonKind == FinishReasonKind.NORMAL || finishReasonKind == FinishReasonKind.MALFORMED;
    }

    private static FinishReasonKind orUnknown(FinishReasonKind kind) {
        return kind == null ? FinishReasonKind.UNKNOWN : kind;
    }

    private static String message(String finishReason, FinishReasonKind kind) {
        StringBuilder text = new StringBuilder("The model returned an empty response (no text and no tool calls)");
        if (finishReason != null) {
            text.append(", finish reason: ").append(finishReason);
        }
        switch (kind) {
            case TOKEN_LIMIT -> text
                .append(". The output token limit was reached before any text; increase max_tokens or reduce the reasoning budget");
            case CONTEXT_WINDOW -> text
                .append(". The input filled the model's context window; shorten the conversation or the tool output");
            case BLOCKED -> text.append(". The provider's content filter or guardrail may have blocked the request or the output");
            default -> {
            }
        }
        return text.append('.').toString();
    }

    /** 400 when only a change to the request can help, 502 for an unusable reply from the provider. */
    private static RestStatus statusFor(FinishReasonKind kind) {
        return switch (kind) {
            case TOKEN_LIMIT, CONTEXT_WINDOW, BLOCKED -> RestStatus.BAD_REQUEST;
            default -> RestStatus.BAD_GATEWAY;
        };
    }
}
