/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.model;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.opensearch.ml.common.MLAgentType;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.input.execute.agent.AgentInput;
import org.opensearch.ml.common.input.execute.agent.ContentBlock;
import org.opensearch.ml.common.input.execute.agent.InputType;
import org.opensearch.ml.common.input.execute.agent.Message;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;

/**
 * Abstract base class for model providers
 */
public abstract class ModelProvider {

    // Finish reasons of the OpenAI, Anthropic, Bedrock Converse and Gemini APIs, lower-cased; one name means the same in each
    private static final Set<String> DEFAULT_NORMAL_REASONS = Set.of("stop", "end_turn", "stop_sequence", "finish_reason_unspecified");
    private static final Set<String> DEFAULT_MALFORMED_REASONS = Set
        .of("malformed_model_output", "malformed_tool_use", "malformed_function_call", "other");
    private static final Set<String> DEFAULT_TOKEN_LIMIT_REASONS = Set.of("length", "max_tokens");
    private static final Set<String> DEFAULT_CONTEXT_WINDOW_REASONS = Set.of("model_context_window_exceeded");
    private static final Set<String> DEFAULT_BLOCKED_REASONS = Set
        .of(
            "content_filter",
            "content_filtered",
            "guardrail_intervened",
            "refusal",
            "safety",
            "recitation",
            "blocklist",
            "prohibited_content",
            "spii",
            "image_safety",
            "image_prohibited_content",
            "image_recitation",
            "block_reason_unspecified"
        );

    /**
     * Validates that a parameter value is a valid number. Prevents JSON injection
     * via malformed numeric parameters that could break the JSON structure.
     *
     * @param value the parameter value to validate
     * @param paramName the parameter name (for error messages)
     * @return the validated value string
     * @throws IllegalArgumentException if the value is not a valid number
     */
    protected static String validateNumericParameter(String value, String paramName) {
        if (value == null) {
            throw new IllegalArgumentException(paramName + " must not be null");
        }
        try {
            Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(paramName + " must be a valid number, got: " + value);
        }
        return value;
    }

    /**
     * Validates that a parameter value is a positive integer, for values placed unquoted into a request
     * body template. Surrounding whitespace is ignored.
     *
     * @param value the parameter value to validate
     * @param paramName the parameter name (for error messages)
     * @return the validated value, trimmed
     * @throws IllegalArgumentException if the value is not a positive integer
     */
    protected static String validatePositiveIntegerParameter(String value, String paramName) {
        if (value == null) {
            throw new IllegalArgumentException(paramName + " must not be null");
        }
        String trimmed = value.trim();
        try {
            if (Integer.parseInt(trimmed) > 0) {
                return trimmed;
            }
        } catch (NumberFormatException e) {
            // Falls through to the error below
        }
        throw new IllegalArgumentException(paramName + " must be a positive integer, got: " + value);
    }

    /**
     * Creates a connector for this model provider
     * @param modelName the model name (e.g., "us.anthropic.claude-3-7-sonnet-20250219-v1:0")
     * @param credential credential map for the connector
     * @param modelParameters additional model parameters
     * @return configured Connector
     */
    public abstract Connector createConnector(String modelName, Map<String, String> credential, Map<String, String> modelParameters);

    /**
     * Creates MLRegisterModelInput for this model provider
     * @param modelName the model name
     * @param connector the connector to use
     * @param modelParameters additional model parameters
     * @return configured MLRegisterModelInput
     */
    public abstract MLRegisterModelInput createModelInput(String modelName, Connector connector, Map<String, String> modelParameters);

    /**
     * Gets the LLM interface for function calling
     * @return the LLM interface string, or null if not supported
     */
    public abstract String getLLMInterface();

    // Input mapping methods for converting standardized AgentInput to provider-specific parameters

    /**
     * Maps simple text input to provider-specific request body parameters.
     * Each provider implements this to convert text to their specific format.
     *
     * @param text the text input
     * @return Map of parameters for the provider's request body template
     */
    public abstract Map<String, String> mapTextInput(String text, MLAgentType type);

    /**
     * Maps multi-modal content blocks to provider-specific request body parameters.
     * Each provider implements this to convert content blocks to their specific format.
     *
     * @param contentBlocks the list of content blocks
     * @return Map of parameters for the provider's request body template
     */
    public abstract Map<String, String> mapContentBlocks(List<ContentBlock> contentBlocks, MLAgentType type);

    /**
     * Maps message-based conversation to provider-specific request body parameters.
     * Each provider implements this to convert messages to their specific format.
     *
     * @param messages the list of messages
     * @return Map of parameters for the provider's request body template
     */
    public abstract Map<String, String> mapMessages(List<Message> messages, MLAgentType type);

    /**
     * Extracts the message portion from a full LLM response.
     * Each provider knows its own response format (e.g., Bedrock: output.message, OpenAI: choices[0].message).
     *
     * @param responseData the full LLM response data map
     * @return JSON string of just the message portion, or null if extraction fails
     */
    public abstract String extractMessageFromResponse(Map<String, ?> responseData);

    /**
     * The provider's reason for ending a response, read from the full LLM response (for example
     * OpenAI {@code finish_reason}, Bedrock {@code stopReason}, Gemini {@code finishReason}).
     * Used to explain an empty reply and decide whether retrying it can help.
     *
     * @param responseData the full LLM response data map
     * @return the finish reason as the provider reports it, or null if it reports none
     */
    public String extractFinishReason(Map<String, ?> responseData) {
        return null;
    }

    /**
     * What a finish reason from {@link #extractFinishReason} means for an empty reply. The default knows the
     * OpenAI, Anthropic, Bedrock Converse and Gemini reasons; override it for a provider whose reasons mean
     * something else. No reason at all counts as a normal stop.
     *
     * @param finishReason the finish reason as the provider reports it; may be null
     * @return the kind of finish reason, never null
     */
    public FinishReasonKind classifyFinishReason(String finishReason) {
        String reason = normalizedFinishReason(finishReason);
        if (reason.isEmpty() || DEFAULT_NORMAL_REASONS.contains(reason)) {
            return FinishReasonKind.NORMAL;
        }
        if (DEFAULT_TOKEN_LIMIT_REASONS.contains(reason)) {
            return FinishReasonKind.TOKEN_LIMIT;
        }
        if (DEFAULT_CONTEXT_WINDOW_REASONS.contains(reason)) {
            return FinishReasonKind.CONTEXT_WINDOW;
        }
        if (DEFAULT_BLOCKED_REASONS.contains(reason)) {
            return FinishReasonKind.BLOCKED;
        }
        if (DEFAULT_MALFORMED_REASONS.contains(reason)) {
            return FinishReasonKind.MALFORMED;
        }
        return FinishReasonKind.UNKNOWN;
    }

    /** Lower case and trimmed, so reasons compare the same whatever casing the provider uses; "" for null. */
    private static String normalizedFinishReason(String finishReason) {
        return finishReason == null ? "" : finishReason.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Whether a response is a reply with nothing in it: the provider's usual response shape, but no text
     * and no tool calls (for example only reasoning, or no content at all after a token limit). The agent
     * reports such a reply as empty, and may retry it. A response that can't be read for any other reason
     * is reported as an unexpected format instead.
     *
     * The default is false, so every unreadable response is reported as an unexpected format.
     *
     * @param responseData the full LLM response data map
     * @return true if the response is well formed but has no text and no tool calls
     */
    public boolean isEmptyReply(Map<String, ?> responseData) {
        return false;
    }

    /**
     * Parses an provider-specific format response message JSON string into a unified Message object.
     *
     * @param json JSON string in the provider's native message format
     * @return a Message with content blocks
     */
    public abstract Message parseToUnifiedMessage(String json);

    /**
     * Parses a provider-specific message into one or more unified messages. Override when one
     * message can carry several tool results, as Gemini's can. Defaults to
     * {@link #parseToUnifiedMessage}.
     *
     * @param json JSON string in the provider's native message format
     * @return the parsed messages; empty if the message has no content
     */
    public List<Message> parseToUnifiedMessages(String json) {
        Message message = parseToUnifiedMessage(json);
        return message == null ? List.of() : List.of(message);
    }

    /**
     * Adds prompt-cache breakpoints after the tool definitions and at the end of the conversation, when
     * the agent's model parameters enable them (see {@link org.opensearch.ml.common.agent.PromptCacheSettings}).
     * V2 agent runners call this on every request, once the request parameters hold the mapped messages
     * ({@code body}) and the rendered tools ({@code _tools}); implementations check each flag themselves.
     * The breakpoint after the system prompt is part of the connector's request template instead, because it
     * does not change between requests.
     *
     * The default does nothing, for providers that don't support explicit cache breakpoints.
     *
     * @param llmParams the request parameters to update in place
     * @param messages the messages that {@code body} was mapped from
     * @param type the agent type
     * @param modelParameters the agent's model parameters; may be null
     */
    public void applyPromptCache(
        Map<String, String> llmParams,
        List<Message> messages,
        MLAgentType type,
        Map<String, String> modelParameters
    ) {}

    /**
     * Maps standardized AgentInput to provider-specific request body parameters.
     * This is the main entry point that delegates to the specific mapping methods.
     *
     * @param agentInput the standardized agent input
     * @return Map of parameters for the provider's request body template
     * @throws IllegalArgumentException if input type is unsupported
     */
    public Map<String, String> mapAgentInput(AgentInput agentInput, MLAgentType type) {
        if (agentInput == null || agentInput.getInput() == null) {
            throw new IllegalArgumentException("AgentInput and its input field cannot be null");
        }

        InputType inputType = agentInput.getInputType();
        return switch (inputType) {
            case TEXT -> mapTextInput((String) agentInput.getInput(), type);
            case CONTENT_BLOCKS -> {
                @SuppressWarnings("unchecked")
                List<ContentBlock> blocks = (List<ContentBlock>) agentInput.getInput();
                yield mapContentBlocks(blocks, type);
            }
            case MESSAGES -> {
                @SuppressWarnings("unchecked")
                List<Message> messages = (List<Message>) agentInput.getInput();
                yield mapMessages(messages, type);
            }
            default -> throw new IllegalArgumentException("Unsupported input type: " + inputType);
        };
    }
}
