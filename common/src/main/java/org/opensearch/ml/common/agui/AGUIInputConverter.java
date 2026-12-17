/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.agui;

import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_ARGUMENTS;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_CONTENT;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_CONTEXT;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_FORWARDED_PROPS;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_FUNCTION;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_ID;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_MESSAGES;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_NAME;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_ROLE;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_RUN_ID;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_STATE;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_THREAD_ID;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_TOOLS;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_TOOL_CALLS;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_TOOL_CALL_ID;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_FIELD_TYPE;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_CONTEXT;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_FORWARDED_PROPS;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_LOAD_CHAT_HISTORY;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_RUN_ID;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_STATE;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_THREAD_ID;
import static org.opensearch.ml.common.agui.AGUIConstants.AGUI_PARAM_TOOLS;
import static org.opensearch.ml.common.utils.StringUtils.getStringField;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.dataset.remote.RemoteInferenceInputDataSet;
import org.opensearch.ml.common.input.execute.agent.AgentInput;
import org.opensearch.ml.common.input.execute.agent.AgentMLInput;
import org.opensearch.ml.common.input.execute.agent.ContentBlock;
import org.opensearch.ml.common.input.execute.agent.ContentType;
import org.opensearch.ml.common.input.execute.agent.DocumentContent;
import org.opensearch.ml.common.input.execute.agent.ImageContent;
import org.opensearch.ml.common.input.execute.agent.Message;
import org.opensearch.ml.common.input.execute.agent.SourceType;
import org.opensearch.ml.common.input.execute.agent.ToolCall;
import org.opensearch.ml.common.input.execute.agent.VideoContent;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class AGUIInputConverter {

    private static final Gson gson = new Gson();

    public static boolean isAGUIInput(String inputJson) {
        try {
            JsonObject jsonObj = JsonParser.parseString(inputJson).getAsJsonObject();

            // Check required fields exist
            if (!jsonObj.has(AGUI_FIELD_THREAD_ID)
                || !jsonObj.has(AGUI_FIELD_RUN_ID)
                || !jsonObj.has(AGUI_FIELD_STATE)
                || !jsonObj.has(AGUI_FIELD_MESSAGES)
                || !jsonObj.has(AGUI_FIELD_TOOLS)
                || !jsonObj.has(AGUI_FIELD_CONTEXT)
                || !jsonObj.has(AGUI_FIELD_FORWARDED_PROPS)) {
                return false;
            }

            // Validate messages is an array
            JsonElement messages = jsonObj.get(AGUI_FIELD_MESSAGES);
            if (!messages.isJsonArray()) {
                return false;
            }

            // Validate tools is an array
            JsonElement tools = jsonObj.get(AGUI_FIELD_TOOLS);
            if (!tools.isJsonArray()) {
                return false;
            }

            // Validate context is an array
            JsonElement context = jsonObj.get(AGUI_FIELD_CONTEXT);
            if (!context.isJsonArray()) {
                return false;
            }

            return true;
        } catch (Exception e) {
            log.error("Failed to parse input as JSON for AG-UI detection", e);
            return false;
        }
    }

    public static AgentMLInput convertFromAGUIInput(String aguiInputJson, String agentId, String tenantId, boolean isAsync) {
        try {
            JsonObject aguiInput = JsonParser.parseString(aguiInputJson).getAsJsonObject();

            String threadId = getStringField(aguiInput, AGUI_FIELD_THREAD_ID);
            String runId = getStringField(aguiInput, AGUI_FIELD_RUN_ID);
            JsonElement state = aguiInput.get(AGUI_FIELD_STATE);
            JsonElement messages = aguiInput.get(AGUI_FIELD_MESSAGES);
            JsonElement tools = aguiInput.get(AGUI_FIELD_TOOLS);
            JsonElement context = aguiInput.get(AGUI_FIELD_CONTEXT);
            JsonElement forwardedProps = aguiInput.get(AGUI_FIELD_FORWARDED_PROPS);

            Map<String, String> parameters = new HashMap<>();
            parameters.put(AGUI_PARAM_THREAD_ID, threadId);
            parameters.put(AGUI_PARAM_RUN_ID, runId);
            // Use threadId as memory_id for conversation history
            parameters.put("memory_id", threadId);

            if (state != null) {
                parameters.put(AGUI_PARAM_STATE, gson.toJson(state));
            }

            if (tools != null) {
                parameters.put(AGUI_PARAM_TOOLS, gson.toJson(tools));
            }

            if (context != null) {
                parameters.put(AGUI_PARAM_CONTEXT, gson.toJson(context));
            }

            if (forwardedProps != null) {
                parameters.put(AGUI_PARAM_FORWARDED_PROPS, gson.toJson(forwardedProps));
            }

            RemoteInferenceInputDataSet inputDataSet = RemoteInferenceInputDataSet.builder().parameters(parameters).build();
            AgentMLInput agentMLInput = new AgentMLInput(agentId, tenantId, FunctionName.AGENT, inputDataSet, isAsync);

            // Convert AG-UI messages to standard Message format
            if (messages != null && messages.isJsonArray()) {
                JsonArray messagesArray = messages.getAsJsonArray();
                List<Message> agentMessages = convertAGUIMessages(messagesArray);

                if (agentMessages.isEmpty()) {
                    // Empty messages means "load previous conversation history"
                    parameters.put(AGUI_PARAM_LOAD_CHAT_HISTORY, "true");
                } else {
                    AgentInput agentInput = new AgentInput(agentMessages);
                    agentMLInput.setAgentInput(agentInput);
                }
            }

            log.debug("Converted AG-UI input to ML-Commons format for agent: {}", agentId);
            return agentMLInput;

        } catch (Exception e) {
            log.error("Failed to convert AG-UI input to ML-Commons format", e);
            throw new IllegalArgumentException("Invalid AG-UI input format", e);
        }
    }

    /**
     * Converts AG-UI messages to standard Message format.
     * Preserves tool-related data in Message objects for proper handling by ModelProviders.
     */
    private static List<Message> convertAGUIMessages(JsonArray aguiMessages) {
        List<Message> messages = new ArrayList<>();

        for (JsonElement msgElement : aguiMessages) {
            if (!msgElement.isJsonObject()) {
                continue;
            }

            JsonObject aguiMsg = msgElement.getAsJsonObject();
            String role = getStringField(aguiMsg, AGUI_FIELD_ROLE);

            if (role == null) {
                continue;
            }

            // Parse content blocks
            List<ContentBlock> contentBlocks = parseContent(aguiMsg.get(AGUI_FIELD_CONTENT));

            // Create message with role and content
            Message message = new Message(role, contentBlocks);

            // Preserve tool calls for assistant messages
            if ("assistant".equalsIgnoreCase(role) && aguiMsg.has(AGUI_FIELD_TOOL_CALLS)) {
                JsonElement toolCallsElement = aguiMsg.get(AGUI_FIELD_TOOL_CALLS);
                if (toolCallsElement.isJsonArray()) {
                    List<ToolCall> toolCalls = parseToolCalls(toolCallsElement.getAsJsonArray());
                    message.setToolCalls(toolCalls);
                }
            }

            // Preserve tool call ID for tool result messages
            if ("tool".equalsIgnoreCase(role) && aguiMsg.has(AGUI_FIELD_TOOL_CALL_ID)) {
                String toolCallId = getStringField(aguiMsg, AGUI_FIELD_TOOL_CALL_ID);
                message.setToolCallId(toolCallId);
            }

            messages.add(message);
        }

        return messages;
    }

    /**
     * Parses AG-UI tool calls array into ToolCall objects. An optional "thoughtSignature" on a tool call
     * is kept, as with agent input messages: Gemini thinking models reject replayed calls without it.
     */
    private static List<ToolCall> parseToolCalls(JsonArray toolCallsArray) {
        List<ToolCall> toolCalls = new ArrayList<>();

        for (JsonElement toolCallElement : toolCallsArray) {
            if (!toolCallElement.isJsonObject()) {
                continue;
            }

            JsonObject toolCallObj = toolCallElement.getAsJsonObject();
            String id = getStringField(toolCallObj, "id");
            String type = getStringField(toolCallObj, "type");
            JsonElement functionElement = toolCallObj.get("function");

            if (id != null && functionElement != null && functionElement.isJsonObject()) {
                JsonObject functionObj = functionElement.getAsJsonObject();
                String name = getStringField(functionObj, "name");
                String arguments = getStringField(functionObj, "arguments");

                if (name != null && arguments != null) {
                    ToolCall.ToolFunction function = new ToolCall.ToolFunction(name, arguments);
                    ToolCall toolCall = new ToolCall(id, type, function, getStringField(toolCallObj, "thoughtSignature"));
                    toolCalls.add(toolCall);
                }
            }
        }

        return toolCalls;
    }

    /**
     * Parses AG-UI content field into ContentBlock objects.
     */
    private static List<ContentBlock> parseContent(JsonElement contentElement) {
        List<ContentBlock> contentBlocks = new ArrayList<>();

        if (contentElement == null || contentElement.isJsonNull()) {
            return contentBlocks;
        }

        if (contentElement.isJsonPrimitive()) {
            // Simple text content
            ContentBlock textBlock = new ContentBlock();
            textBlock.setType(ContentType.TEXT);
            textBlock.setText(contentElement.getAsString());
            contentBlocks.add(textBlock);
        } else if (contentElement.isJsonArray()) {
            // Multi-modal content array
            JsonArray contentArray = contentElement.getAsJsonArray();
            for (JsonElement element : contentArray) {
                if (element.isJsonObject()) {
                    ContentBlock block = parseContentBlock(element.getAsJsonObject());
                    if (block != null) {
                        contentBlocks.add(block);
                    }
                }
            }
        }

        return contentBlocks;
    }

    /**
     * Parses a single InputContent block from AG-UI format.
     */
    private static ContentBlock parseContentBlock(JsonObject blockObj) {
        if (!blockObj.has("type")) {
            return null;
        }

        String type = blockObj.get("type").getAsString();

        if ("text".equals(type)) {
            ContentBlock block = new ContentBlock();
            block.setType(ContentType.TEXT);
            if (blockObj.has("text")) {
                block.setText(blockObj.get("text").getAsString());
            }
            return block;
        } else if ("binary".equals(type)) {
            return parseBinaryContent(blockObj);
        }

        return null;
    }

    /**
     * Parses AG-UI BinaryInputContent for images, videos, and documents.
     * Only base64-encoded data is supported; URL-based content is not yet supported.
     */
    private static ContentBlock parseBinaryContent(JsonObject binaryObj) {
        if (!binaryObj.has("mimeType")) {
            return null;
        }
        if (!binaryObj.has("data")) {
            log.debug("AG-UI BinaryInputContent with url is not yet supported, skipping");
            return null;
        }

        String mimeType = binaryObj.get("mimeType").getAsString();
        String format = extractFormat(mimeType);
        String data = binaryObj.get("data").getAsString();
        String prefix = mimeType.substring(0, Math.max(0, mimeType.indexOf('/')));

        ContentBlock block = new ContentBlock();
        switch (prefix) {
            case "image":
                block.setType(ContentType.IMAGE);
                block.setImage(new ImageContent(SourceType.BASE64, format, data));
                return block;
            case "video":
                block.setType(ContentType.VIDEO);
                block.setVideo(new VideoContent(SourceType.BASE64, format, data));
                return block;
            case "text":
            case "application":
                block.setType(ContentType.DOCUMENT);
                block.setDocument(new DocumentContent(SourceType.BASE64, format, data));
                return block;
            default:
                return null;
        }
    }

    /**
     * Reconstructs the full MIME type from a document format suffix.
     */
    private static String reconstructDocumentMimeType(String format) {
        switch (format) {
            case "plain":
            case "csv":
            case "markdown":
            case "html":
            case "xml":
            case "tab-separated-values":
                return "text/" + format;
            default:
                return "application/" + format;
        }
    }

    /**
     * Extracts format from mimeType (e.g., "image/png" -> "png").
     */
    private static String extractFormat(String mimeType) {
        int slashIndex = mimeType.indexOf('/');
        if (slashIndex >= 0 && slashIndex < mimeType.length() - 1) {
            return mimeType.substring(slashIndex + 1);
        }
        return mimeType;
    }

    /**
     * Converts internal Message objects to AGUI-compatible format
     *
     * @param messages the list of internal Message objects
     * @return list of maps in AGUI message format
     */
    public static List<Map<String, Object>> convertToAGUIFormat(List<Message> messages) {
        List<Map<String, Object>> aguiMessages = new ArrayList<>();
        if (messages == null) {
            return aguiMessages;
        }

        for (Message message : messages) {
            Map<String, Object> aguiMsg = new HashMap<>();
            aguiMsg.put(AGUI_FIELD_ID, UUID.randomUUID().toString());
            aguiMsg.put(AGUI_FIELD_ROLE, message.getRole());

            // Convert content blocks
            List<ContentBlock> contentBlocks = message.getContent();
            if (contentBlocks != null && !contentBlocks.isEmpty()) {
                if (contentBlocks.size() == 1 && contentBlocks.get(0).getType() == ContentType.TEXT) {
                    // Single text block → string form
                    aguiMsg.put(AGUI_FIELD_CONTENT, contentBlocks.get(0).getText());
                } else {
                    // Multiple/multimodal blocks → array form
                    List<Map<String, Object>> contentArray = new ArrayList<>();
                    for (ContentBlock block : contentBlocks) {
                        Map<String, Object> contentMap = new HashMap<>();
                        if (block.getType() == ContentType.TEXT) {
                            contentMap.put("type", "text");
                            contentMap.put("text", block.getText());
                        } else if (block.getType() == ContentType.IMAGE && block.getImage() != null) {
                            contentMap.put("type", "binary");
                            contentMap.put("mimeType", "image/" + block.getImage().getFormat());
                            contentMap.put("data", block.getImage().getData());
                        } else if (block.getType() == ContentType.VIDEO && block.getVideo() != null) {
                            contentMap.put("type", "binary");
                            contentMap.put("mimeType", "video/" + block.getVideo().getFormat());
                            contentMap.put("data", block.getVideo().getData());
                        } else if (block.getType() == ContentType.DOCUMENT && block.getDocument() != null) {
                            contentMap.put("type", "binary");
                            contentMap.put("mimeType", reconstructDocumentMimeType(block.getDocument().getFormat()));
                            contentMap.put("data", block.getDocument().getData());
                        }
                        if (!contentMap.isEmpty()) {
                            contentArray.add(contentMap);
                        }
                    }
                    aguiMsg.put(AGUI_FIELD_CONTENT, contentArray);
                }
            }

            // Preserve tool calls for assistant messages
            if (message.getToolCalls() != null && !message.getToolCalls().isEmpty()) {
                List<Map<String, Object>> toolCallsList = new ArrayList<>();
                for (ToolCall toolCall : message.getToolCalls()) {
                    Map<String, Object> toolCallMap = new HashMap<>();
                    toolCallMap.put(AGUI_FIELD_ID, toolCall.getId());
                    toolCallMap.put(AGUI_FIELD_TYPE, toolCall.getType());
                    if (toolCall.getFunction() != null) {
                        Map<String, String> functionMap = new HashMap<>();
                        functionMap.put(AGUI_FIELD_NAME, toolCall.getFunction().getName());
                        functionMap.put(AGUI_FIELD_ARGUMENTS, toolCall.getFunction().getArguments());
                        toolCallMap.put(AGUI_FIELD_FUNCTION, functionMap);
                    }
                    toolCallsList.add(toolCallMap);
                }
                aguiMsg.put(AGUI_FIELD_TOOL_CALLS, toolCallsList);
            }

            // Preserve tool call ID for tool result messages
            if (message.getToolCallId() != null) {
                aguiMsg.put(AGUI_FIELD_TOOL_CALL_ID, message.getToolCallId());
            }

            aguiMessages.add(aguiMsg);
        }

        return aguiMessages;
    }

    /**
     * Appends context to the latest user message in the messages list.
     * Context is prepended to the last text content block of the latest user message.
     *
     * @param messages the list of messages to modify
     * @param contextArray the context array from AG-UI input
     */
    public static void appendContextToLatestUserMessage(List<Message> messages, JsonArray contextArray) {
        if (messages == null || messages.isEmpty() || contextArray == null || contextArray.size() == 0) {
            return;
        }

        // Find the latest user message (iterate from end)
        Message latestUserMessage = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message message = messages.get(i);
            if ("user".equalsIgnoreCase(message.getRole())) {
                latestUserMessage = message;
                break;
            }
        }

        if (latestUserMessage == null) {
            log.debug("No user message found to append context to, skipping context appending");
            return;
        }

        // Build context string from context array
        StringBuilder contextBuilder = new StringBuilder();
        contextBuilder.append("Context:\n");
        for (JsonElement contextItemElement : contextArray) {
            if (contextItemElement.isJsonObject()) {
                JsonObject contextItem = contextItemElement.getAsJsonObject();
                String description = getStringField(contextItem, "description");
                String value = getStringField(contextItem, "value");

                if (description != null && value != null) {
                    contextBuilder.append("- ").append(description).append(": ").append(value).append("\n");
                }
            }
        }
        contextBuilder.append("\n");

        // Prepend context to the last text content block
        List<ContentBlock> contentBlocks = latestUserMessage.getContent();
        if (contentBlocks != null && !contentBlocks.isEmpty()) {
            // Find the last text content block
            ContentBlock lastTextBlock = null;
            for (int i = contentBlocks.size() - 1; i >= 0; i--) {
                ContentBlock block = contentBlocks.get(i);
                if (block.getType() == ContentType.TEXT) {
                    lastTextBlock = block;
                    break;
                }
            }

            if (lastTextBlock != null) {
                String originalText = lastTextBlock.getText();
                String newText = contextBuilder.toString() + originalText;
                lastTextBlock.setText(newText);
                log.debug("AG-UI: Appended context to latest user message");
            } else {
                // should not happen as user message has to have content
                log.warn("No text content block found in latest user message, skipping context appending");
            }
        } else {
            // should not happen as requests will always contain at least one user message
            log.debug("No content blocks found in latest user message, skipping context appending");
        }
    }
}
