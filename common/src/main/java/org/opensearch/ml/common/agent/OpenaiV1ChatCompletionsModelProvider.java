/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.text.StringEscapeUtils;
import org.apache.commons.text.StringSubstitutor;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLAgentType;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorClientConfig;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.input.execute.agent.ContentBlock;
import org.opensearch.ml.common.input.execute.agent.ContentType;
import org.opensearch.ml.common.input.execute.agent.ImageContent;
import org.opensearch.ml.common.input.execute.agent.Message;
import org.opensearch.ml.common.input.execute.agent.SourceType;
import org.opensearch.ml.common.input.execute.agent.ToolCall;
import org.opensearch.ml.common.model.ModelProvider;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.ml.common.utils.ToolUtils;

/**
 * Model provider for OpenAI Chat Completions API.
 *
 * This provider uses template-based parameter substitution with StringSubstitutor
 * to create the request body. Different input types (text, content blocks, messages)
 * use different body templates that are parameterized and filled in at runtime.
 *
 * The main request body template uses ${parameters.body} which gets populated
 * with the appropriate message structure based on the input type.
 *
 * Template parameters are uniquely named to avoid conflicts:
 * - Text input: ${parameters.user_text}
 * - Content blocks: ${parameters.content_array}
 * - Messages: ${parameters.messages_array}
 * - Content types use prefixed parameters: ${parameters.content_text}, ${parameters.image_format}, etc.
 * - Source types are dynamically mapped: BASE64 → data URI format, URL → direct URL
 *
 * All parameters consistently use the ${parameters.} prefix for uniformity.
 *
 * Supported content types:
 * - TEXT: Fully supported
 * - IMAGE: Supported (BASE64 and URL formats)
 * - VIDEO: NOT supported in Chat Completions API (throws IllegalArgumentException)
 * - DOCUMENT: NOT supported in Chat Completions API (throws IllegalArgumentException)
 *
 * Reasoning effort, read from the agent's model_parameters:
 * - Set: sent as given, without temperature and top_p.
 * - Not set, gpt-6-luna or gpt-6-sol: sent as "none", because they reject function tools with any other effort.
 * - Not set, any other model: not sent.
 */
// todo: refactor the processing so providers have to only provide the constants
public class OpenaiV1ChatCompletionsModelProvider extends ModelProvider {

    // The system message carries a default because not every caller of this connector sets system_prompt.
    // Every agent runner does (AbstractV2AgentRunner for V2, MLChatAgentRunner#constructLLMParams for V1
    // conversational and AG_UI, MLPlanExecuteAndReflectAgentRunner for PER), but a direct _predict against
    // the auto-created model runs without a runner, and an unfilled placeholder is rejected by
    // Connector#validatePayload.
    // Unlike the other *_TEMPLATE constants here this one is a fragment, not a standalone JSON value: it
    // carries the trailing comma that separates it from whatever message follows it in the array.
    private static final String SYSTEM_MESSAGE_TEMPLATE =
        "{\"role\":\"system\",\"content\":\"${parameters.system_prompt:-You are a helpful assistant}\"},";

    private static final String REQUEST_BODY_TEMPLATE = "{\"model\":\"${parameters.model}\","
        + "\"messages\":["
        + SYSTEM_MESSAGE_TEMPLATE
        + "${parameters._chat_history:-}${parameters.body}${parameters._interactions:-}]"
        + "${parameters.tool_configs:-}"
        + ",\"max_completion_tokens\":${parameters.max_tokens:-4096}"
        + ",\"temperature\":${parameters.temperature:-1.0}"
        + "${parameters.top_p_field:-}}";

    private static final String REQUEST_BODY_REASONING_TEMPLATE = "{\"model\":\"${parameters.model}\","
        + "\"messages\":["
        + SYSTEM_MESSAGE_TEMPLATE
        + "${parameters._chat_history:-}${parameters.body}${parameters._interactions:-}]"
        + "${parameters.tool_configs:-}"
        + ",\"max_completion_tokens\":${parameters.max_tokens:-4096}"
        + ",\"reasoning_effort\":\"${parameters.reasoning_effort}\"}";

    // REQUEST_BODY_TEMPLATE plus reasoning_effort "none". The value is fixed rather than a placeholder, so an effort
    // passed at execute time can't be combined with temperature, which the model only accepts with "none".
    private static final String REQUEST_BODY_NO_REASONING_TEMPLATE = "{\"model\":\"${parameters.model}\","
        + "\"messages\":["
        + SYSTEM_MESSAGE_TEMPLATE
        + "${parameters._chat_history:-}${parameters.body}${parameters._interactions:-}]"
        + "${parameters.tool_configs:-}"
        + ",\"max_completion_tokens\":${parameters.max_tokens:-4096}"
        + ",\"reasoning_effort\":\"none\""
        + ",\"temperature\":${parameters.temperature:-1.0}"
        + "${parameters.top_p_field:-}}";

    // Body templates for different input types
    private static final String TEXT_INPUT_BODY_TEMPLATE = "{\"role\":\"user\",\"content\":\"${parameters.user_text}\"}";

    private static final String CONTENT_BLOCKS_BODY_TEMPLATE = "{\"role\":\"user\",\"content\":[${parameters.content_array}]}";

    // Content block templates for multi-modal content
    private static final String TEXT_CONTENT_TEMPLATE = "{\"type\":\"text\",\"text\":\"${parameters.content_text}\"}";

    private static final String IMAGE_CONTENT_BASE64_TEMPLATE =
        "{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/${parameters.image_format};base64,${parameters.image_data}\"}}";

    private static final String IMAGE_CONTENT_URL_TEMPLATE =
        "{\"type\":\"image_url\",\"image_url\":{\"url\":\"${parameters.image_data}\"}}";

    private static final String MESSAGE_TEMPLATE = "{\"role\":\"${parameters.msg_role}\",\"content\":[${parameters.msg_content_array}]}";

    private static final String MESSAGE_WITH_TOOL_CALLS_TEMPLATE =
        "{\"role\":\"${parameters.msg_role}\",\"content\":[${parameters.msg_content_array}],\"tool_calls\":[${parameters.tool_calls_array}]}";

    private static final String MESSAGE_WITH_TOOL_CALL_ID_TEMPLATE =
        "{\"role\":\"${parameters.msg_role}\",\"content\":[${parameters.msg_content_array}],\"tool_call_id\":\"${parameters.tool_call_id}\"}";

    private static final String OPENAI_REASONING_EFFORT = "reasoning_effort";

    // Models that default to a reasoning effort with which Chat Completions rejects function tools, and that accept
    // "none". Not every reasoning model accepts "none" (gpt-6.2-sol rejects it), so this can't apply to all of them.
    // The optional suffix matches dated snapshots.
    private static final Pattern NO_REASONING_BY_DEFAULT_MODELS = Pattern.compile("gpt-6-(luna|sol)(-\\d{4}-\\d{2}-\\d{2})?");

    @Override
    public Connector createConnector(String modelId, Map<String, String> credential, Map<String, String> modelParameters) {
        Map<String, String> parameters = new HashMap<>();
        parameters.put("model", modelId);

        // Override with any provided model parameters
        if (modelParameters != null) {
            parameters.putAll(modelParameters);
            if (modelParameters.containsKey("top_p")) {
                String topPValue = validateNumericParameter(modelParameters.get("top_p"), "top_p");
                parameters.put("top_p_field", ", \"top_p\": " + topPValue);
            }
        }

        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Authorization", "Bearer ${credential.openai_api_key}");

        ConnectorAction predictAction = ConnectorAction
            .builder()
            .actionType(ConnectorAction.ActionType.PREDICT)
            .method("POST")
            .url("https://api.openai.com/v1/chat/completions")
            .headers(headers)
            .requestBody(requestBodyTemplate(parameters))
            .build();

        // Set agent connector to have default 3 retries
        ConnectorClientConfig connectorClientConfig = new ConnectorClientConfig();
        connectorClientConfig.setMaxRetryTimes(3);

        return HttpConnector
            .builder()
            .name("Auto-generated OpenAI connector for Agent")
            .description("Auto-generated connector for OpenAI Chat Completions API")
            .version("1")
            .protocol(ConnectorProtocols.HTTP)
            .parameters(parameters)
            .credential(credential != null ? credential : new HashMap<>())
            .actions(List.of(predictAction))
            .connectorClientConfig(connectorClientConfig)
            .build();
    }

    /**
     * Picks the request body for the connector parameters, which hold the model that is sent: model_parameters can
     * override the agent's model_id.
     */
    private static String requestBodyTemplate(Map<String, String> parameters) {
        if (parameters.containsKey(OPENAI_REASONING_EFFORT)) {
            return REQUEST_BODY_REASONING_TEMPLATE;
        }
        String model = parameters.get("model");
        if (model != null && NO_REASONING_BY_DEFAULT_MODELS.matcher(model).matches()) {
            return REQUEST_BODY_NO_REASONING_TEMPLATE;
        }
        return REQUEST_BODY_TEMPLATE;
    }

    @Override
    public MLRegisterModelInput createModelInput(String modelName, Connector connector, Map<String, String> modelParameters) {
        return MLRegisterModelInput
            .builder()
            .functionName(FunctionName.REMOTE)
            .modelName("Auto-generated model for " + modelName)
            .description("Auto-generated model for agent")
            .connector(connector)
            .build();
    }

    @Override
    public String getLLMInterface() {
        return "openai/v1/chat/completions";
    }

    @Override
    public Map<String, String> mapTextInput(String text, MLAgentType type) {
        Map<String, String> parameters = new HashMap<>();

        // Use StringSubstitutor for parameter replacement
        Map<String, String> templateParams = new HashMap<>();
        // ToDo: Remove workaround once PER supports messages format
        if (type == MLAgentType.PLAN_EXECUTE_AND_REFLECT) {
            templateParams.put("user_text", "${parameters.prompt}");
        } else {
            templateParams.put("user_text", StringEscapeUtils.escapeJson(text));
        }

        StringSubstitutor substitutor = new StringSubstitutor(templateParams, "${parameters.", "}");
        String body = substitutor.replace(TEXT_INPUT_BODY_TEMPLATE);
        parameters.put("body", body);

        return parameters;
    }

    @Override
    public Map<String, String> mapContentBlocks(List<ContentBlock> contentBlocks, MLAgentType type) {
        Map<String, String> parameters = new HashMap<>();

        // Use StringSubstitutor for parameter replacement
        String contentArray = buildContentArrayFromBlocks(contentBlocks, type);
        Map<String, String> templateParams = new HashMap<>();
        templateParams.put("content_array", contentArray);

        StringSubstitutor substitutor = new StringSubstitutor(templateParams, "${parameters.", "}");
        String body = substitutor.replace(CONTENT_BLOCKS_BODY_TEMPLATE);
        parameters.put("body", body);

        return parameters;
    }

    @Override
    public Map<String, String> mapMessages(List<Message> messages, MLAgentType type) {
        Map<String, String> parameters = new HashMap<>();
        String messagesString = buildMessagesArray(messages, type);
        parameters.put("body", messagesString);
        // todo: Merge function calling code into this class
        // body is added to no_escape_params as the json constructed is a sequence of objects and not a valid json
        // it becomes valid as REQUEST_BODY_TEMPLATE wraps this in an array
        parameters.put(ToolUtils.NO_ESCAPE_PARAMS, "_chat_history,_tools,_interactions,tool_configs,body");
        return parameters;
    }

    /**
     * Builds content array from content blocks using templates for OpenAI Chat Completions API.
     * Supports text and image content types.
     * Throws IllegalArgumentException for unsupported VIDEO and DOCUMENT content types.
     */
    private String buildContentArrayFromBlocks(List<ContentBlock> blocks, MLAgentType type) {
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }

        StringBuilder contentArray = new StringBuilder();
        boolean first = true;
        for (ContentBlock block : blocks) {
            if (!first) {
                contentArray.append(",");
            }
            first = false;

            switch (block.getType()) {
                case TEXT:
                    Map<String, Object> textParams = new HashMap<>();
                    // ToDo: Remove workaround after PER supports messages format
                    if (type == MLAgentType.PLAN_EXECUTE_AND_REFLECT) {
                        textParams.put("content_text", "${parameters.prompt}");
                    } else {
                        textParams.put("content_text", StringEscapeUtils.escapeJson(block.getText()));
                    }
                    StringSubstitutor textSubstitutor = new StringSubstitutor(textParams, "${parameters.", "}");
                    contentArray.append(textSubstitutor.replace(TEXT_CONTENT_TEMPLATE));
                    break;
                case IMAGE:
                    ImageContent image = block.getImage();
                    Map<String, Object> imageParams = new HashMap<>();
                    imageParams.put("image_format", image.getFormat());
                    imageParams.put("image_data", StringEscapeUtils.escapeJson(image.getData()));
                    // Map SourceType to OpenAI API format
                    String imageTemplate = mapImageSourceTypeToOpenAI(image.getType());
                    StringSubstitutor imageSubstitutor = new StringSubstitutor(imageParams, "${parameters.", "}");
                    contentArray.append(imageSubstitutor.replace(imageTemplate));
                    break;
                case VIDEO:
                    // TODO: Video support would require separate Videos API integration
                    throw new IllegalArgumentException("Video content is not supported in OpenAI Chat Completions API. ");
                case DOCUMENT:
                    // TODO: Document support would require separate API integration
                    throw new IllegalArgumentException("Document content is not supported in OpenAI Chat Completions API. ");
                default:
                    // Skip unsupported content types
                    break;
            }
        }

        return contentArray.toString();
    }

    /**
     * Builds messages array using templates for OpenAI Chat Completions API.
     * Converts messages to conversation history format, handling tool calls and results.
     */
    private String buildMessagesArray(List<Message> messages, MLAgentType type) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }

        StringBuilder messagesArray = new StringBuilder();
        boolean first = true;
        for (Message message : messages) {
            if (!first) {
                messagesArray.append(",");
            }
            first = false;

            String contentArray = buildContentArrayFromBlocks(message.getContent(), type);
            Map<String, Object> msgParams = new HashMap<>();
            msgParams.put("msg_role", message.getRole());
            msgParams.put("msg_content_array", contentArray);

            // Determine which template to use based on message properties
            String template = MESSAGE_TEMPLATE;

            // Assistant messages with tool calls
            if ("assistant".equalsIgnoreCase(message.getRole()) && message.getToolCalls() != null && !message.getToolCalls().isEmpty()) {
                String toolCallsArray = buildToolCallsArray(message.getToolCalls());
                msgParams.put("tool_calls_array", toolCallsArray);
                template = MESSAGE_WITH_TOOL_CALLS_TEMPLATE;
            }
            // Tool result messages
            else if ("tool".equalsIgnoreCase(message.getRole()) && message.getToolCallId() != null) {
                msgParams.put("tool_call_id", message.getToolCallId());
                template = MESSAGE_WITH_TOOL_CALL_ID_TEMPLATE;
            }

            StringSubstitutor msgSubstitutor = new StringSubstitutor(msgParams, "${parameters.", "}");
            messagesArray.append(msgSubstitutor.replace(template));
        }

        return messagesArray.toString();
    }

    /**
     * Builds tool calls array for OpenAI Chat Completions API format.
     */
    private String buildToolCallsArray(List<ToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return "";
        }

        StringBuilder toolCallsArray = new StringBuilder();
        boolean first = true;
        for (ToolCall toolCall : toolCalls) {
            if (!first) {
                toolCallsArray.append(",");
            }
            first = false;

            Map<String, Object> params = new HashMap<>();
            params.put("tool_call_id", toolCall.getId());
            params.put("tool_call_type", toolCall.getType() != null ? toolCall.getType() : "function");
            params.put("function_name", toolCall.getFunction().getName());
            params.put("function_arguments", StringEscapeUtils.escapeJson(toolCall.getFunction().getArguments()));

            String template =
                "{\"id\":\"${parameters.tool_call_id}\",\"type\":\"${parameters.tool_call_type}\",\"function\":{\"name\":\"${parameters.function_name}\",\"arguments\":\"${parameters.function_arguments}\"}}";
            StringSubstitutor substitutor = new StringSubstitutor(params, "${parameters.", "}");
            toolCallsArray.append(substitutor.replace(template));
        }

        return toolCallsArray.toString();
    }

    /**
     * Maps SourceType to OpenAI Chat Completions API image format.
     * Returns the appropriate template based on the source type.
     *
     * @param sourceType the source type from image content
     * @return the corresponding OpenAI API template string
     * @throws IllegalArgumentException if sourceType is null or unsupported
     */
    private String mapImageSourceTypeToOpenAI(SourceType sourceType) {
        if (sourceType == null) {
            String supportedTypes = Stream.of(SourceType.values()).map(SourceType::name).collect(Collectors.joining(", "));
            throw new IllegalArgumentException("Image source type is required. Supported types: " + supportedTypes);
        }
        return switch (sourceType) {
            case BASE64 -> IMAGE_CONTENT_BASE64_TEMPLATE;
            case URL -> IMAGE_CONTENT_URL_TEMPLATE;
            default -> {
                String supportedTypes = Stream.of(SourceType.values()).map(SourceType::name).collect(Collectors.joining(", "));
                throw new IllegalArgumentException("Unsupported image source type. Supported types: " + supportedTypes);
            }
        };
    }

    /**
     * Extracts the message JSON from an OpenAI Chat Completions API response.
     * Navigates the response structure to retrieve the message object at choices[0].message.
     *
     * Expected response structure:
     * {"choices": [{"message": {"role": "assistant", "content": "..."}}]}
     *
     * @param responseData Map containing the OpenAI Chat Completions API response data
     * @return JSON string representation of the message object, or null if not found
     */
    @Override
    public String extractMessageFromResponse(Map<String, ?> responseData) {
        if (responseData == null) {
            return null;
        }

        Object choicesObj = responseData.get("choices");
        if (choicesObj instanceof List) {
            @SuppressWarnings("unchecked")
            List<?> choicesList = (List<?>) choicesObj;
            if (!choicesList.isEmpty() && choicesList.get(0) instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, ?> choiceMap = (Map<String, ?>) choicesList.get(0);
                Object messageObj = choiceMap.get("message");
                if (messageObj != null) {
                    return StringUtils.toJson(messageObj);
                }
            }
        }

        return null;
    }

    /**
     * Extracts the finish reason from an OpenAI Chat Completions API response, read from choices[0].finish_reason
     * (for example "stop" or "length"). A refusal is reported as "refusal": OpenAI puts it in message.refusal
     * and still sets finish_reason to "stop".
     *
     * @param responseData Map containing the OpenAI Chat Completions API response data
     * @return the finish reason, or null if not present
     */
    @Override
    public String extractFinishReason(Map<String, ?> responseData) {
        Map<?, ?> choice = firstChoice(responseData);
        if (choice == null) {
            return null;
        }
        if (choice.get("message") instanceof Map<?, ?> message && message.get("refusal") instanceof String refusal && !refusal.isBlank()) {
            return "refusal";
        }
        Object reason = choice.get("finish_reason");
        return reason == null ? null : reason.toString();
    }

    /**
     * A reply is empty when choices[0].message has no content (null, "" or an empty list) and no tool calls.
     * A refusal has no content either, and is reported through its finish reason.
     */
    @Override
    public boolean isEmptyReply(Map<String, ?> responseData) {
        Map<?, ?> choice = firstChoice(responseData);
        if (choice == null || !(choice.get("message") instanceof Map<?, ?> message)) {
            return false;
        }
        Object content = message.get("content");
        boolean noContent = content == null
            || (content instanceof String text && text.isEmpty())
            || (content instanceof List<?> parts && parts.isEmpty());
        Object toolCalls = message.get("tool_calls");
        return noContent && (toolCalls == null || (toolCalls instanceof List<?> calls && calls.isEmpty()));
    }

    private static Map<?, ?> firstChoice(Map<String, ?> responseData) {
        Object choicesObj = responseData == null ? null : responseData.get("choices");
        if (choicesObj instanceof List<?> choices && !choices.isEmpty() && choices.get(0) instanceof Map<?, ?> choice) {
            return choice;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    @Override
    public Message parseToUnifiedMessage(String json) {
        Map<String, Object> parsed = StringUtils.fromJson(json, "response");
        if (parsed == null) {
            return null;
        }

        String role = (String) parsed.get("role");
        List<ContentBlock> textBlocks = new ArrayList<>();
        List<ToolCall> parsedToolCalls = new ArrayList<>();

        // OpenAI content can be a string or null
        Object contentObj = parsed.get("content");
        if (contentObj instanceof String contentStr && !contentStr.isEmpty()) {
            ContentBlock block = new ContentBlock();
            block.setType(ContentType.TEXT);
            block.setText(contentStr);
            textBlocks.add(block);
        }

        // Assistant messages with tool_calls
        List<Map<String, Object>> toolCallsList = (List<Map<String, Object>>) parsed.get("tool_calls");
        if (toolCallsList != null) {
            for (Map<String, Object> tc : toolCallsList) {
                String id = tc.get("id") != null ? String.valueOf(tc.get("id")) : "";
                String type = tc.get("type") != null ? String.valueOf(tc.get("type")) : "function";
                Map<String, Object> function = (Map<String, Object>) tc.get("function");
                if (function != null) {
                    String name = String.valueOf(function.getOrDefault("name", ""));
                    String arguments = function.get("arguments") != null ? String.valueOf(function.get("arguments")) : "{}";
                    parsedToolCalls.add(new ToolCall(id, type, new ToolCall.ToolFunction(name, arguments)));
                }
            }
        }

        // Tool result messages with tool_call_id (role=tool, content=string)
        String toolCallId = (String) parsed.get("tool_call_id");

        if (textBlocks.isEmpty() && parsedToolCalls.isEmpty() && toolCallId == null) {
            return null;
        }

        Message msg = new Message();
        msg.setRole(role != null ? role : "assistant");
        msg.setContent(textBlocks.isEmpty() ? null : textBlocks);
        if (!parsedToolCalls.isEmpty()) {
            msg.setToolCalls(parsedToolCalls);
        }
        if (toolCallId != null) {
            msg.setToolCallId(toolCallId);
        }
        return msg;
    }
}
