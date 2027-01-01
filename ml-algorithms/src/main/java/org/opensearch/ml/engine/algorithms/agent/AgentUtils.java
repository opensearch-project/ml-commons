/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.agent;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.opensearch.core.xcontent.XContentParserUtils.ensureExpectedToken;
import static org.opensearch.ml.common.CommonValue.MCP_CONNECTORS_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_CONNECTOR_ID_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_SYNC_CLIENT;
import static org.opensearch.ml.common.CommonValue.ML_CONNECTOR_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.agent.MLMemorySpec.MEMORY_CONTAINER_ID_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.CREDENTIAL_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.ENDPOINT_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.MEMORY_ENDPOINT_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.ROLE_ARN_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.ROLE_ARN_SNAKE_CASE_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.USER_ID_FIELD;
import static org.opensearch.ml.common.utils.StringUtils.getParameterMap;
import static org.opensearch.ml.common.utils.StringUtils.gson;
import static org.opensearch.ml.common.utils.StringUtils.isJson;
import static org.opensearch.ml.common.utils.StringUtils.toJson;
import static org.opensearch.ml.common.utils.ToolUtils.buildToolParameters;
import static org.opensearch.ml.common.utils.ToolUtils.getToolName;
import static org.opensearch.ml.engine.algorithms.agent.MLAgentExecutor.MESSAGE_HISTORY_LIMIT;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.ACTION;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.ACTION_INPUT;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.CHAT_HISTORY;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.CONTEXT;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.EXAMPLES;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.FINAL_ANSWER;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.OS_INDICES;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.THOUGHT;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.THOUGHT_RESPONSE;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.TOOL_DESCRIPTIONS;
import static org.opensearch.ml.engine.algorithms.agent.MLChatAgentRunner.TOOL_NAMES;
import static org.opensearch.ml.engine.algorithms.agent.MLPlanExecuteAndReflectAgentRunner.RESPONSE_FIELD;
import static org.opensearch.ml.engine.algorithms.agent.MLPlanExecuteAndReflectAgentRunner.TENANT_ID_FIELD;
import static org.opensearch.ml.engine.memory.ConversationIndexMemory.APP_TYPE;
import static org.opensearch.ml.engine.memory.ConversationIndexMemory.LAST_N_INTERACTIONS;

import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.AccessController;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.text.StringEscapeUtils;
import org.apache.commons.text.StringSubstitutor;
import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchException;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.get.GetResponse;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.LoggingDeprecationHandler;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.common.xcontent.json.JsonXContent;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.Strings;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.ml.common.MLAgentType;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.agent.MLAgent;
import org.opensearch.ml.common.agent.MLMemorySpec;
import org.opensearch.ml.common.agent.MLToolSpec;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.connector.McpConnector;
import org.opensearch.ml.common.connector.McpStreamableHttpConnector;
import org.opensearch.ml.common.input.execute.agent.ContentBlock;
import org.opensearch.ml.common.input.execute.agent.ContentType;
import org.opensearch.ml.common.input.execute.agent.Message;
import org.opensearch.ml.common.output.model.ModelTensor;
import org.opensearch.ml.common.output.model.ModelTensorOutput;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.ml.engine.MLEngineClassLoader;
import org.opensearch.ml.engine.algorithms.remote.McpConnectorExecutor;
import org.opensearch.ml.engine.algorithms.remote.McpStreamableHttpConnectorExecutor;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.function_calling.FunctionCalling;
import org.opensearch.ml.engine.memory.ConversationIndexMemory;
import org.opensearch.ml.engine.memory.ConversationIndexMessage;
import org.opensearch.ml.engine.tools.McpSseTool;
import org.opensearch.ml.engine.tools.McpStreamableHttpTool;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.transport.client.Client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;

import io.modelcontextprotocol.client.McpSyncClient;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.log4j.Log4j2;

@Log4j2
public class AgentUtils {

    public static final String SELECTED_TOOLS = "selected_tools";
    public static final String PROMPT_PREFIX = "prompt.prefix";
    public static final String PROMPT_SUFFIX = "prompt.suffix";
    public static final String RESPONSE_FORMAT_INSTRUCTION = "prompt.format_instruction";
    public static final String TOOL_RESPONSE = "prompt.tool_response";
    public static final String PROMPT_CHAT_HISTORY_PREFIX = "prompt.chat_history_prefix";
    public static final String DISABLE_TRACE = "disable_trace";
    public static final String VERBOSE = "verbose";
    public static final String INCLUDE_TOKEN_USAGE = "include_token_usage";
    public static final String LLM_GEN_INPUT = "llm_generated_input";

    public static final String LLM_RESPONSE_EXCLUDE_PATH = "llm_response_exclude_path";
    public static final String LLM_RESPONSE_FILTER = "llm_response_filter";
    public static final String TOOL_RESULT = "tool_result";
    public static final String TOOL_CALL_ID = "tool_call_id";
    public static final String LLM_INTERFACE_BEDROCK_CONVERSE = "bedrock/converse";
    public static final String LLM_INTERFACE_BEDROCK_CONVERSE_CLAUDE = "bedrock/converse/claude";
    public static final String LLM_INTERFACE_OPENAI_V1_CHAT_COMPLETIONS = "openai/v1/chat/completions";
    public static final String LLM_INTERFACE_BEDROCK_CONVERSE_DEEPSEEK_R1 = "bedrock/converse/deepseek_r1";
    public static final String LLM_INTERFACE_GEMINI_V1BETA_GENERATE_CONTENT = "gemini/v1beta/generatecontent";
    public static final String LLM_INTERFACE_ANTHROPIC_V1_MESSAGES = "anthropic/v1/messages";

    public static final String TOOL_CALLS_PATH = "tool_calls_path";
    public static final String TOOL_CALLS_TOOL_NAME = "tool_calls.tool_name";
    public static final String TOOL_CALLS_TOOL_INPUT = "tool_calls.tool_input";
    public static final String TOOL_CALL_ID_PATH = "tool_calls.id_path";
    public static final String TOKEN_USAGE_PATH = "token_usage_path";
    private static final String NAME = "name";
    private static final String DESCRIPTION = "description";
    private static final Pattern ADDITIONAL_PROPERTIES_PATTERN = Pattern
        .compile(",\\s*\"additionalProperties\"\\s*:\\s*(?:false|true)", Pattern.CASE_INSENSITIVE);

    private static final Set<String> MCP_SYSTEM_RUNTIME_RESOURCE_KEYS = Set.of(MCP_SYNC_CLIENT);

    public static final String AGENT_LLM_MODEL_ID = "agent_llm_model_id";

    public static final String TOOLS = "_tools";
    public static final String TOOL_CONFIGS = "tool_configs";
    public static final String TOOL_TEMPLATE = "tool_template";
    public static final String INTERACTION_TEMPLATE_ASSISTANT_TOOL_CALLS = "interaction_template.assistant_tool_calls";
    public static final String INTERACTION_TEMPLATE_ASSISTANT_TOOL_CALLS_PATH = "interaction_template.assistant_tool_calls_path";
    public static final String INTERACTION_TEMPLATE_ASSISTANT_TOOL_CALLS_EXCLUDE_PATH =
        "interaction_template.assistant_tool_calls_exclude_path";
    public static final String INTERACTIONS_PREFIX = "${_interactions.";
    public static final String LLM_FINAL_RESPONSE_POST_FILTER = "llm_final_response_post_filter";
    public static final String LLM_FINISH_REASON_PATH = "llm_finish_reason_path";
    public static final String LLM_FINISH_REASON_TOOL_USE = "llm_finish_reason_tool_use";
    public static final String TOOL_FILTERS_FIELD = "tool_filters";
    public static final String TOOL_DESCRIPTIONS_FIELD = "tool_descriptions";
    // Connector problems ml-commons finds itself. Their messages name only the connector id, so an agent run can return them.
    static final String CONNECTOR_NOT_FOUND_MESSAGE = "Failed to find connector";
    static final String NOT_AN_MCP_CONNECTOR_MESSAGE = " is not of type McpConnector or McpStreamableHttpConnector";
    public static final String MEMORY_CONFIGURATION_FIELD = "memory_configuration";
    public static final String AGENT_TYPE_PARAM = "agent_type";

    // For function calling, do not escape the below params in connector by default
    public static final String DEFAULT_NO_ESCAPE_PARAMS = "_chat_history,_tools,_interactions,tool_configs";

    public static final String DEFAULT_DATETIME_FORMAT = "yyyy-MM-dd'T'HH:mm:ss'Z'";
    public static final String DEFAULT_DATETIME_PREFIX = "Current date and time: ";
    private static final ZoneId UTC_ZONE = ZoneId.of("UTC");

    public static String addExamplesToPrompt(Map<String, String> parameters, String prompt) {
        Map<String, String> examplesMap = new HashMap<>();
        if (parameters.containsKey(EXAMPLES)) {
            String examples = parameters.get(EXAMPLES);
            List<String> exampleList = gson.fromJson(examples, List.class);
            StringBuilder exampleBuilder = new StringBuilder();
            exampleBuilder.append("EXAMPLES\n--------\n");
            String examplesPrefix = Optional
                .ofNullable(parameters.get("examples.prefix"))
                .orElse("You should follow and learn from examples defined in <examples>: \n" + "<examples>\n");
            String examplesSuffix = Optional.ofNullable(parameters.get("examples.suffix")).orElse("</examples>\n");
            exampleBuilder.append(examplesPrefix);

            String examplePrefix = Optional.ofNullable(parameters.get("examples.example.prefix")).orElse("<example>\n");
            String exampleSuffix = Optional.ofNullable(parameters.get("examples.example.suffix")).orElse("\n</example>\n");
            for (String example : exampleList) {
                exampleBuilder.append(examplePrefix).append(example).append(exampleSuffix);
            }
            exampleBuilder.append(examplesSuffix);
            examplesMap.put(EXAMPLES, exampleBuilder.toString());
        } else {
            examplesMap.put(EXAMPLES, "");
        }
        StringSubstitutor substitutor = new StringSubstitutor(examplesMap, "${parameters.", "}");
        return substitutor.replace(prompt);
    }

    public static String addPrefixSuffixToPrompt(Map<String, String> parameters, String prompt) {
        Map<String, String> prefixMap = new HashMap<>();
        String prefix = parameters.getOrDefault(PROMPT_PREFIX, "");
        String suffix = parameters.getOrDefault(PROMPT_SUFFIX, "");
        prefixMap.put(PROMPT_PREFIX, prefix);
        prefixMap.put(PROMPT_SUFFIX, suffix);
        StringSubstitutor substitutor = new StringSubstitutor(prefixMap, "${parameters.", "}");
        return substitutor.replace(prompt);
    }

    public static String addToolsToPrompt(Map<String, Tool> tools, Map<String, String> parameters, List<String> inputTools, String prompt) {
        if (parameters.containsKey(TOOL_TEMPLATE)) {
            return addToolsToFunctionCalling(tools, parameters, inputTools, prompt);
        } else {
            return addToolsToPromptString(tools, parameters, inputTools, prompt);
        }
    }

    public static String addToolsToFunctionCalling(
        Map<String, Tool> tools,
        Map<String, String> parameters,
        List<String> inputTools,
        String prompt
    ) {
        String toolTemplate = parameters.get(TOOL_TEMPLATE);
        List<String> toolInfos = new ArrayList<>();
        for (String toolName : inputTools) {
            if (!tools.containsKey(toolName)) {
                throw new IllegalArgumentException("Tool [" + toolName + "] not registered for model");
            }
            Tool tool = tools.get(toolName);
            Map<String, Object> toolParams = new HashMap<>();
            toolParams.put(NAME, StringEscapeUtils.escapeJson(tool.getName()));
            toolParams.put(DESCRIPTION, StringEscapeUtils.escapeJson(tool.getDescription()));
            Map<String, ?> attributes = tool.getAttributes();
            if (attributes != null) {
                for (String key : attributes.keySet()) {
                    toolParams.put("attributes." + key, attributes.get(key));
                }
                // For Gemini, reduce input_schema to the subset its function declarations accept
                if (parameters.containsKey("gemini.schema.cleaner") && attributes.containsKey("input_schema")) {
                    String schema = String.valueOf(attributes.get("input_schema"));
                    String cleanedSchema = cleanSchemaForGemini(schema);
                    toolParams.put("attributes.input_schema_cleaned", cleanedSchema);
                }
            }
            StringSubstitutor substitutor = new StringSubstitutor(toolParams, "${tool.", "}");
            String chatQuestionMessage = substitutor.replace(toolTemplate);
            toolInfos.add(chatQuestionMessage);
        }
        parameters.put(TOOLS, String.join(", ", toolInfos));
        // With no tools, blank the tool config block: Bedrock Converse rejects "toolConfig": {"tools": []}.
        // Blank rather than remove, so ${parameters.tool_configs} without a default still resolves and a
        // connector-level tool_configs can't win the parameter merge.
        if (toolInfos.isEmpty()) {
            parameters.put(TOOL_CONFIGS, "");
        }

        // Setting ${parameters.tool_descriptions} / ${parameters.tool_names} values to empty string
        // if not set explicitly.
        parameters.put(TOOL_DESCRIPTIONS, parameters.getOrDefault(TOOL_DESCRIPTIONS, ""));
        parameters.put(TOOL_NAMES, parameters.getOrDefault(TOOL_NAMES, ""));
        return prompt;
    }

    /** Keys under which JSON Schema keeps shared definitions; "defs" is how "$defs" arrives from some MCP servers. */
    private static final List<String> SCHEMA_DEFINITION_KEYS = List.of("$defs", "defs", "definitions");
    /** The Schema fields Gemini function declarations accept; any other field fails the whole request. */
    private static final Set<String> GEMINI_SCHEMA_FIELDS = Set
        .of(
            "type",
            "format",
            "title",
            "description",
            "nullable",
            "enum",
            "items",
            "minItems",
            "maxItems",
            "properties",
            "required",
            "minProperties",
            "maxProperties",
            "minimum",
            "maximum",
            "minLength",
            "maxLength",
            "pattern",
            "example",
            "anyOf",
            "propertyOrdering",
            "default"
        );
    private static final int MAX_SCHEMA_REF_DEPTH = 10;
    /** Bounds the schema objects inlined from references, so definitions that fan out can't grow exponentially. */
    private static final int MAX_INLINED_SCHEMA_OBJECTS = 1000;

    /** State for cleaning one tool schema: the original document, to resolve pointers, and the work done so far. */
    private static final class GeminiSchemaContext {
        private final JsonObject root;
        private final Map<String, JsonObject> cleanedDefinitions = new HashMap<>();
        private final Map<String, Integer> definitionSizes = new HashMap<>();
        private final Set<String> expanding = new HashSet<>();
        private int inlineBudget = MAX_INLINED_SCHEMA_OBJECTS;
        /** References replaced by an object schema because of a cycle, the depth limit or the budget. */
        private int cuts;

        private GeminiSchemaContext(JsonObject root) {
            this.root = root;
            // The root itself is being expanded: a "#" reference back to it is a cycle.
            expanding.add("#");
        }
    }

    /**
     * Reduces a tool's JSON input schema to what Gemini function declarations accept. Only the fields of
     * Gemini's Schema are kept, at schema positions (never property names): "oneOf" becomes "anyOf", a
     * string "const" becomes a one-value "enum", "allOf" is merged into its schema, a type list such as
     * ["string", "null"] becomes a single type and "nullable", and an enum of non-string values is noted in
     * the description. "$ref" is rejected, so references are inlined by their full JSON pointer; an
     * unresolvable or recursive one, or one past the inlining budget, becomes a plain object schema. The
     * schema's own top-level reference is always inlined, so a tool never loses all of its parameters.
     * Falls back to {@link #removeAdditionalPropertiesFromSchema} if the schema isn't a JSON object.
     */
    public static String cleanSchemaForGemini(String schema) {
        if (schema == null || schema.trim().isEmpty()) {
            return schema;
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(schema).getAsJsonObject();
        } catch (Exception e) {
            return removeAdditionalPropertiesFromSchema(schema);
        }
        return gson.toJson(cleanGeminiSchemaNode(root, new GeminiSchemaContext(root)));
    }

    private static JsonObject cleanGeminiSchemaNode(JsonObject node, GeminiSchemaContext context) {
        if (node.has("$ref")) {
            JsonObject siblings = node.deepCopy();
            JsonObject resolved = resolveSchemaRef(siblings.remove("$ref"), context, node == context.root);
            // Keys next to "$ref" (typically a description) refine the referenced schema.
            for (Map.Entry<String, com.google.gson.JsonElement> entry : cleanGeminiSchemaNode(siblings, context).entrySet()) {
                resolved.add(entry.getKey(), entry.getValue());
            }
            return resolved;
        }
        JsonObject cleaned = new JsonObject();
        com.google.gson.JsonArray anyOf = new com.google.gson.JsonArray();
        List<JsonObject> allOf = new ArrayList<>();
        com.google.gson.JsonElement enumValues = null;
        com.google.gson.JsonElement constValue = null;
        for (Map.Entry<String, com.google.gson.JsonElement> entry : node.entrySet()) {
            String key = entry.getKey();
            com.google.gson.JsonElement value = entry.getValue();
            switch (key) {
                case "properties" -> cleaned
                    .add(key, value.isJsonObject() ? cleanGeminiProperties(value.getAsJsonObject(), context) : value);
                case "items" -> cleaned.add(key, cleanGeminiSchemaElement(value, context));
                // Gemini has no oneOf; anyOf is the closest it accepts.
                case "anyOf", "oneOf" -> {
                    com.google.gson.JsonElement options = cleanGeminiSchemaElement(value, context);
                    if (options.isJsonArray()) {
                        anyOf.addAll(options.getAsJsonArray());
                    }
                }
                case "allOf" -> {
                    if (value.isJsonArray()) {
                        for (com.google.gson.JsonElement part : value.getAsJsonArray()) {
                            if (part.isJsonObject()) {
                                allOf.add(cleanGeminiSchemaNode(part.getAsJsonObject(), context));
                            }
                        }
                    }
                }
                case "type" -> addGeminiType(cleaned, value);
                case "enum" -> enumValues = value;
                case "const" -> constValue = value;
                default -> {
                    if (GEMINI_SCHEMA_FIELDS.contains(key)) {
                        cleaned.add(key, value);
                    }
                }
            }
        }
        // After the loop, so the type and description are already in place
        if (enumValues != null) {
            addGeminiEnum(cleaned, enumValues);
        } else if (constValue != null) {
            addGeminiConst(cleaned, constValue);
        }
        if (!anyOf.isEmpty()) {
            cleaned.add("anyOf", anyOf);
        }
        for (JsonObject part : allOf) {
            mergeGeminiSchema(cleaned, part);
        }
        return cleaned;
    }

    /** Gemini's type is a single value: ["X", "null"] becomes X and nullable, and a union of types leaves it open. */
    private static void addGeminiType(JsonObject cleaned, com.google.gson.JsonElement type) {
        if (!type.isJsonArray()) {
            cleaned.add("type", type);
            return;
        }
        List<com.google.gson.JsonElement> types = new ArrayList<>();
        boolean nullable = false;
        for (com.google.gson.JsonElement item : type.getAsJsonArray()) {
            if (item.isJsonPrimitive() && "null".equals(item.getAsString())) {
                nullable = true;
            } else {
                types.add(item);
            }
        }
        if (types.size() == 1) {
            cleaned.add("type", types.get(0));
        }
        if (nullable) {
            cleaned.addProperty("nullable", true);
        }
    }

    /**
     * Gemini's enum lists string values. A null value makes the schema nullable. Other values are kept as
     * strings for a string schema; for any other schema the enum is dropped and its values go in the description.
     */
    private static void addGeminiEnum(JsonObject cleaned, com.google.gson.JsonElement values) {
        if (!values.isJsonArray()) {
            return;
        }
        com.google.gson.JsonArray nonNull = new com.google.gson.JsonArray();
        boolean allStrings = true;
        boolean allPrimitives = true;
        for (com.google.gson.JsonElement value : values.getAsJsonArray()) {
            if (value.isJsonNull()) {
                cleaned.addProperty("nullable", true);
                continue;
            }
            nonNull.add(value);
            allStrings &= value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
            allPrimitives &= value.isJsonPrimitive();
        }
        if (nonNull.isEmpty()) {
            return;
        }
        if (allStrings) {
            cleaned.add("enum", nonNull);
        } else if (allPrimitives && isGeminiStringSchema(cleaned)) {
            com.google.gson.JsonArray strings = new com.google.gson.JsonArray();
            nonNull.forEach(value -> strings.add(value.getAsString()));
            cleaned.add("enum", strings);
        } else {
            addAllowedValuesToDescription(cleaned, nonNull);
        }
    }

    /**
     * A string const becomes a one-value enum. Any other const keeps or infers its type, and its value goes in
     * the description, since Gemini's enum takes strings only.
     */
    private static void addGeminiConst(JsonObject cleaned, com.google.gson.JsonElement value) {
        if (!value.isJsonPrimitive()) {
            return;
        }
        com.google.gson.JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isString()) {
            com.google.gson.JsonArray single = new com.google.gson.JsonArray();
            single.add(primitive);
            cleaned.add("enum", single);
            if (!cleaned.has("type")) {
                cleaned.addProperty("type", "string");
            }
            return;
        }
        if (!cleaned.has("type")) {
            boolean whole = primitive.isNumber() && primitive.getAsBigDecimal().stripTrailingZeros().scale() <= 0;
            cleaned.addProperty("type", primitive.isBoolean() ? "boolean" : whole ? "integer" : "number");
        }
        com.google.gson.JsonArray single = new com.google.gson.JsonArray();
        single.add(primitive);
        addAllowedValuesToDescription(cleaned, single);
    }

    private static boolean isGeminiStringSchema(JsonObject cleaned) {
        com.google.gson.JsonElement type = cleaned.get("type");
        return type != null && type.isJsonPrimitive() && "string".equals(type.getAsString());
    }

    private static void addAllowedValuesToDescription(JsonObject cleaned, com.google.gson.JsonArray values) {
        List<String> shown = new ArrayList<>();
        values.forEach(value -> shown.add(value.isJsonPrimitive() ? value.getAsString() : value.toString()));
        String note = "Allowed values: " + String.join(", ", shown) + ".";
        com.google.gson.JsonElement description = cleaned.get("description");
        String text = description != null && description.isJsonPrimitive() ? description.getAsString() : "";
        cleaned.addProperty("description", text.isBlank() ? note : text + " " + note);
    }

    private static JsonObject cleanGeminiProperties(JsonObject properties, GeminiSchemaContext context) {
        JsonObject cleaned = new JsonObject();
        for (String name : properties.keySet()) {
            com.google.gson.JsonElement property = properties.get(name);
            cleaned.add(name, property.isJsonObject() ? cleanGeminiSchemaNode(property.getAsJsonObject(), context) : property);
        }
        return cleaned;
    }

    private static com.google.gson.JsonElement cleanGeminiSchemaElement(com.google.gson.JsonElement element, GeminiSchemaContext context) {
        if (element.isJsonObject()) {
            return cleanGeminiSchemaNode(element.getAsJsonObject(), context);
        }
        if (element.isJsonArray()) {
            com.google.gson.JsonArray cleaned = new com.google.gson.JsonArray();
            for (com.google.gson.JsonElement item : element.getAsJsonArray()) {
                cleaned.add(item.isJsonObject() ? cleanGeminiSchemaNode(item.getAsJsonObject(), context) : item);
            }
            return cleaned;
        }
        return element;
    }

    /** Merges an allOf part into its schema: properties and required add up, other fields fill gaps. */
    private static void mergeGeminiSchema(JsonObject target, JsonObject part) {
        for (Map.Entry<String, com.google.gson.JsonElement> entry : part.entrySet()) {
            String key = entry.getKey();
            com.google.gson.JsonElement value = entry.getValue();
            if ("properties".equals(key) && value.isJsonObject() && target.has(key) && target.get(key).isJsonObject()) {
                JsonObject properties = target.getAsJsonObject(key);
                for (String name : value.getAsJsonObject().keySet()) {
                    if (!properties.has(name)) {
                        properties.add(name, value.getAsJsonObject().get(name));
                    }
                }
            } else if ("required".equals(key) && value.isJsonArray() && target.has(key) && target.get(key).isJsonArray()) {
                // A copy: the array can still be the one in the original document
                com.google.gson.JsonArray required = target.getAsJsonArray(key).deepCopy();
                for (com.google.gson.JsonElement name : value.getAsJsonArray()) {
                    if (!required.contains(name)) {
                        required.add(name);
                    }
                }
                target.add(key, required);
            } else if (!target.has(key)) {
                target.add(key, value);
            }
        }
    }

    /**
     * Inlines a reference. Each schema object it adds is charged to the inlining budget once: a definition
     * cleaned for the first time is charged only for its own objects, since the references inside it were
     * charged as they were inlined. A definition whose cleaning hit a cut isn't reused: the same reference
     * reached elsewhere, for example less deep, may resolve in full.
     *
     * @param atRoot true for the schema's own top-level reference, which the budget never cuts
     */
    private static JsonObject resolveSchemaRef(com.google.gson.JsonElement ref, GeminiSchemaContext context, boolean atRoot) {
        String pointer = ref != null && ref.isJsonPrimitive() ? ref.getAsString() : "";
        JsonObject cached = context.cleanedDefinitions.get(pointer);
        if (cached != null) {
            int size = context.definitionSizes.get(pointer);
            if (size > context.inlineBudget && !atRoot) {
                return cutSchemaRef(pointer, context, "the inlining budget is used up");
            }
            context.inlineBudget -= size;
            return cached.deepCopy();
        }
        JsonObject target = pointer.startsWith("#") ? resolveJsonPointer(context.root, pointer) : null;
        if (target == null) {
            log.debug("Replacing unresolvable schema reference [{}] with an object schema for Gemini", pointer);
            return objectSchema();
        }
        // A pointer already being expanded is a cycle; expanding it again would grow without bound.
        if (context.expanding.contains(pointer)) {
            return cutSchemaRef(pointer, context, null);
        }
        if (context.expanding.size() > MAX_SCHEMA_REF_DEPTH) {
            return cutSchemaRef(pointer, context, "references are nested more than " + MAX_SCHEMA_REF_DEPTH + " deep");
        }
        if (context.inlineBudget <= 0 && !atRoot) {
            return cutSchemaRef(pointer, context, "the inlining budget is used up");
        }
        int budgetBefore = context.inlineBudget;
        int cutsBefore = context.cuts;
        JsonObject cleaned;
        context.expanding.add(pointer);
        try {
            cleaned = cleanGeminiSchemaNode(target, context);
        } finally {
            context.expanding.remove(pointer);
        }
        int size = countSchemaObjects(cleaned);
        int chargedForNestedReferences = budgetBefore - context.inlineBudget;
        context.inlineBudget -= size - chargedForNestedReferences;
        if (context.cuts != cutsBefore) {
            return cleaned;
        }
        context.cleanedDefinitions.put(pointer, cleaned);
        context.definitionSizes.put(pointer, size);
        return cleaned.deepCopy();
    }

    /**
     * Replaces a reference with an object schema because of a cycle, the depth limit or the budget.
     *
     * @param reason why detail is lost, logged as a warning; null for a cycle, which is expected for recursive types
     */
    private static JsonObject cutSchemaRef(String pointer, GeminiSchemaContext context, String reason) {
        context.cuts++;
        if (reason == null) {
            log.debug("Replacing recursive schema reference [{}] with an object schema for Gemini", pointer);
        } else {
            log.warn("Replacing schema reference [{}] with an object schema for Gemini: {}", pointer, reason);
        }
        return objectSchema();
    }

    private static JsonObject objectSchema() {
        JsonObject fallback = new JsonObject();
        fallback.addProperty("type", "object");
        return fallback;
    }

    /**
     * Resolves a local JSON pointer such as "#/$defs/Item" or "#/properties/a/$defs/B" in the schema
     * document. A definition block also matches under its other names ("$defs", "defs", "definitions").
     */
    private static JsonObject resolveJsonPointer(JsonObject root, String pointer) {
        if (!pointer.startsWith("#/")) {
            return null;
        }
        com.google.gson.JsonElement current = root;
        for (String rawSegment : pointer.substring(2).split("/", -1)) {
            String segment = decodePointerSegment(rawSegment);
            if (current.isJsonObject()) {
                JsonObject object = current.getAsJsonObject();
                com.google.gson.JsonElement next = object.get(segment);
                if (next == null && SCHEMA_DEFINITION_KEYS.contains(segment)) {
                    next = SCHEMA_DEFINITION_KEYS.stream().filter(object::has).findFirst().map(object::get).orElse(null);
                }
                current = next;
            } else if (current.isJsonArray()
                && segment.matches("\\d{1,9}")
                && Integer.parseInt(segment) < current.getAsJsonArray().size()) {
                current = current.getAsJsonArray().get(Integer.parseInt(segment));
            } else {
                current = null;
            }
            if (current == null) {
                return null;
            }
        }
        return current.isJsonObject() ? current.getAsJsonObject() : null;
    }

    /** Undoes URI percent-encoding (as in "%24defs"), then JSON pointer escaping ("~1" for "/", "~0" for "~"). */
    private static String decodePointerSegment(String segment) {
        String decoded = segment;
        if (segment.indexOf('%') >= 0) {
            try {
                decoded = URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                decoded = segment;
            }
        }
        return decoded.replace("~1", "/").replace("~0", "~");
    }

    private static int countSchemaObjects(com.google.gson.JsonElement element) {
        int count = 0;
        if (element.isJsonObject()) {
            count++;
            for (Map.Entry<String, com.google.gson.JsonElement> entry : element.getAsJsonObject().entrySet()) {
                count += countSchemaObjects(entry.getValue());
            }
        } else if (element.isJsonArray()) {
            for (com.google.gson.JsonElement item : element.getAsJsonArray()) {
                count += countSchemaObjects(item);
            }
        }
        return count;
    }

    /**
     * Removes additionalProperties from JSON schema string for API compatibility.
     * Recursively removes additionalProperties from all schema objects (where type: "object").
     * This method can be reused for any API that doesn't support additionalProperties in schemas.
     */
    public static String removeAdditionalPropertiesFromSchema(String schema) {
        if (schema == null || schema.trim().isEmpty()) {
            return schema;
        }
        try {
            // Parse JSON and recursively remove additionalProperties from all schema objects
            JsonObject jsonObject = JsonParser.parseString(schema).getAsJsonObject();
            removeAdditionalPropertiesRecursive(jsonObject);
            return gson.toJson(jsonObject);
        } catch (Exception e) {
            log.warn("Failed to parse schema as JSON, using regex fallback: {}", e.getMessage());
            // Fallback to regex if JSON parsing fails
            return ADDITIONAL_PROPERTIES_PATTERN.matcher(schema).replaceAll("");
        }
    }

    /**
     * Recursively removes additionalProperties from schema objects (objects with type: "object").
     */
    private static void removeAdditionalPropertiesRecursive(com.google.gson.JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            // Remove additionalProperties from schema objects (objects with "type": "object")
            if (obj.has("type") && "object".equals(obj.get("type").getAsString())) {
                obj.remove("additionalProperties");
                // Process nested schema objects in properties
                if (obj.has("properties") && obj.get("properties").isJsonObject()) {
                    JsonObject properties = obj.get("properties").getAsJsonObject();
                    for (String key : properties.keySet()) {
                        removeAdditionalPropertiesRecursive(properties.get(key));
                    }
                }
            }
        } else if (element.isJsonArray()) {
            for (com.google.gson.JsonElement item : element.getAsJsonArray()) {
                removeAdditionalPropertiesRecursive(item);
            }
        }
    }

    public static String addToolsToPromptString(
        Map<String, Tool> tools,
        Map<String, String> parameters,
        List<String> inputTools,
        String prompt
    ) {
        StringBuilder toolsBuilder = new StringBuilder();
        StringBuilder toolNamesBuilder = new StringBuilder();

        String toolsPrefix = Optional
            .ofNullable(parameters.get("agent.tools.prefix"))
            .orElse("You have access to the following tools defined in <tools>: \n" + "<tools>\n");
        String toolsSuffix = Optional.ofNullable(parameters.get("agent.tools.suffix")).orElse("</tools>\n");
        String toolPrefix = Optional.ofNullable(parameters.get("agent.tools.tool.prefix")).orElse("<tool>\n");
        String toolSuffix = Optional.ofNullable(parameters.get("agent.tools.tool.suffix")).orElse("\n</tool>\n");
        toolsBuilder.append(toolsPrefix);
        for (String toolName : inputTools) {
            if (!tools.containsKey(toolName)) {
                throw new IllegalArgumentException("Tool [" + toolName + "] not registered for model");
            }
            toolsBuilder.append(toolPrefix).append(toolName).append(": ").append(tools.get(toolName).getDescription()).append(toolSuffix);
            toolNamesBuilder.append(toolName).append(", ");
        }
        toolsBuilder.append(toolsSuffix);
        Map<String, String> toolsPromptMap = new HashMap<>();
        toolsPromptMap.put(TOOL_DESCRIPTIONS, toolsBuilder.toString());
        toolsPromptMap.put(TOOL_NAMES, toolNamesBuilder.substring(0, toolNamesBuilder.length() - 1));

        if (parameters.containsKey(TOOL_DESCRIPTIONS)) {
            toolsPromptMap.put(TOOL_DESCRIPTIONS, parameters.get(TOOL_DESCRIPTIONS));
        }
        if (parameters.containsKey(TOOL_NAMES)) {
            toolsPromptMap.put(TOOL_NAMES, parameters.get(TOOL_NAMES));
        }
        StringSubstitutor substitutor = new StringSubstitutor(toolsPromptMap, "${parameters.", "}");
        return substitutor.replace(prompt);
    }

    public static String addIndicesToPrompt(Map<String, String> parameters, String prompt) {
        Map<String, String> indicesMap = new HashMap<>();
        if (parameters.containsKey(OS_INDICES)) {
            String indices = parameters.get(OS_INDICES);
            List<String> indicesList = gson.fromJson(indices, List.class);
            StringBuilder indicesBuilder = new StringBuilder();
            String indicesPrefix = Optional
                .ofNullable(parameters.get("opensearch_indices.prefix"))
                .orElse("You have access to the following OpenSearch Index defined in <opensearch_indexes>: \n" + "<opensearch_indexes>\n");
            String indicesSuffix = Optional.ofNullable(parameters.get("opensearch_indices.suffix")).orElse("</opensearch_indexes>\n");
            String indexPrefix = Optional.ofNullable(parameters.get("opensearch_indices.index.prefix")).orElse("<index>\n");
            String indexSuffix = Optional.ofNullable(parameters.get("opensearch_indices.index.suffix")).orElse("\n</index>\n");
            indicesBuilder.append(indicesPrefix);
            for (String e : indicesList) {
                indicesBuilder.append(indexPrefix).append(e).append(indexSuffix);
            }
            indicesBuilder.append(indicesSuffix);
            indicesMap.put(OS_INDICES, indicesBuilder.toString());
        } else {
            indicesMap.put(OS_INDICES, "");
        }
        StringSubstitutor substitutor = new StringSubstitutor(indicesMap, "${parameters.", "}");
        return substitutor.replace(prompt);
    }

    public static String addChatHistoryToPrompt(Map<String, String> parameters, String prompt) {
        Map<String, String> chatHistoryMap = new HashMap<>();
        String chatHistory = parameters.getOrDefault(CHAT_HISTORY, "");
        chatHistoryMap.put(CHAT_HISTORY, chatHistory);
        parameters.put(CHAT_HISTORY, chatHistory);
        StringSubstitutor substitutor = new StringSubstitutor(chatHistoryMap, "${parameters.", "}");
        return substitutor.replace(prompt);
    }

    public static String addContextToPrompt(Map<String, String> parameters, String prompt) {
        Map<String, String> contextMap = new HashMap<>();
        contextMap.put(CONTEXT, parameters.getOrDefault(CONTEXT, ""));
        parameters.put(CONTEXT, contextMap.get(CONTEXT));
        if (!contextMap.isEmpty()) {
            StringSubstitutor substitutor = new StringSubstitutor(contextMap, "${parameters.", "}");
            return substitutor.replace(prompt);
        }
        return prompt;
    }

    public static List<String> MODEL_RESPONSE_PATTERNS = List
        .of("\\{\\s*(\"(thought|action|action_input|final_answer)\"\\s*:\\s*\".*?\"\\s*,?\\s*)+\\}");

    public static String extractModelResponseJson(String text) {
        return extractModelResponseJson(text, null);
    }

    /** A response filter that reads the text of the first content block, such as {@code $.output.message.content[0].text}. */
    private static final Pattern FIRST_BLOCK_TEXT_FILTER = Pattern.compile("^(.+)\\[0]\\.text$");

    /**
     * Reads the LLM's text from a model response with {@code responseFilter}.
     * <p>
     * A filter such as {@code $.output.message.content[0].text} assumes the first content block is the text. A reasoning
     * model can put a block without {@code text} first, such as Claude's {@code reasoningContent} block on Bedrock Converse.
     * When the filter has that form and finds nothing, this reads the text of the first block that has one.
     *
     * @throws PathNotFoundException if the filter matches nothing and, for a first-block filter, no block has text
     */
    public static Object readLLMResponse(Map<String, ?> dataAsMap, String responseFilter) {
        try {
            return JsonPath.read(dataAsMap, responseFilter);
        } catch (PathNotFoundException e) {
            Matcher matcher = FIRST_BLOCK_TEXT_FILTER.matcher(responseFilter.trim());
            if (!matcher.matches()) {
                throw e;
            }
            List<Object> texts;
            try {
                texts = JsonPath.read(dataAsMap, matcher.group(1) + "[?(@.text)].text");
            } catch (PathNotFoundException | ClassCastException ignored) {
                throw e;
            }
            if (texts == null || texts.isEmpty()) {
                throw e;
            }
            return texts.getFirst();
        }
    }

    public static Map<String, String> parseLLMOutput(
        Map<String, String> parameters,
        ModelTensorOutput tmpModelTensorOutput,
        List<String> llmResponsePatterns,
        Set<String> inputTools,
        List<String> interactions,
        FunctionCalling functionCalling
    ) {
        // TODO: Handle Function calling in a different function
        Map<String, String> modelOutput = new HashMap<>();
        Map<String, ?> dataAsMap = tmpModelTensorOutput.getMlModelOutputs().get(0).getMlModelTensors().get(0).getDataAsMap();
        String llmResponseExcludePath = parameters.get(LLM_RESPONSE_EXCLUDE_PATH);
        if (llmResponseExcludePath != null) {
            dataAsMap = removeJsonPath(dataAsMap, llmResponseExcludePath, true);
        }
        if (dataAsMap.size() == 1 && dataAsMap.containsKey(RESPONSE_FIELD)) {
            String llmReasoningResponse = StringUtils.toJson(dataAsMap.get(RESPONSE_FIELD));
            String thoughtResponse = null;
            try {
                thoughtResponse = extractModelResponseJson(llmReasoningResponse, llmResponsePatterns);
                modelOutput.put(THOUGHT_RESPONSE, thoughtResponse);
            } catch (IllegalArgumentException e) {
                modelOutput.put(THOUGHT_RESPONSE, llmReasoningResponse);
                thoughtResponse = llmReasoningResponse;
            }
            parseThoughtResponse(modelOutput, thoughtResponse);
        } else if (parameters.containsKey(TOOL_CALLS_PATH)) {
            modelOutput.put(THOUGHT_RESPONSE, StringUtils.toJson(dataAsMap));
            Object response;
            boolean isToolUseResponse = false;
            try {
                response = JsonPath.read(dataAsMap, parameters.get(LLM_RESPONSE_FILTER));
            } catch (PathNotFoundException e) {
                // If the regular response path fails, try the tool calls path
                Object toolCallsResponse = null;
                PathNotFoundException toolCallsError = null;
                try {
                    toolCallsResponse = JsonPath.read(dataAsMap, parameters.get(TOOL_CALLS_PATH));
                } catch (PathNotFoundException toolCallsNotFound) {
                    toolCallsError = toolCallsNotFound;
                }
                if (toolCallsResponse instanceof List && !((List<?>) toolCallsResponse).isEmpty()) {
                    response = toolCallsResponse;
                    isToolUseResponse = true;
                } else {
                    // No tool calls. The text may follow a block without text, such as a reasoning block.
                    try {
                        response = readLLMResponse(dataAsMap, parameters.get(LLM_RESPONSE_FILTER));
                    } catch (PathNotFoundException noText) {
                        if (toolCallsError != null) {
                            throw toolCallsError;
                        }
                        response = toolCallsResponse;
                        isToolUseResponse = true;
                    }
                }
            }

            String llmFinishReasonPath = parameters.get(LLM_FINISH_REASON_PATH);
            String llmFinishReason = "";
            if (llmFinishReasonPath.startsWith("_llm_response.")) {// TODO: support _llm_response for all other places
                Map<String, Object> llmResponse = StringUtils.fromJson(response.toString(), RESPONSE_FIELD);
                llmFinishReason = JsonPath.read(llmResponse, llmFinishReasonPath.substring("_llm_response.".length()));
            } else {
                llmFinishReason = JsonPath.read(dataAsMap, llmFinishReasonPath);
            }
            if (parameters.get(LLM_FINISH_REASON_TOOL_USE).equalsIgnoreCase(llmFinishReason) || isToolUseResponse) {
                // Handles tool calls
                // TODO: Refactor tool call detection logic into FunctionCalling interface.
                // Currently, we rely on finish_reason to detect tool calls, but some LLMs (e.g., Gemini)
                // use the same finish_reason for both tool calls and final responses. The workaround
                // uses isToolUseResponse flag or checks if functionCalling.handle() returns tool calls.
                // This logic should be centralized in the FunctionCalling interface to handle LLM-specific differences.
                List<Map<String, String>> toolCalls = null;
                try {
                    String toolName = "";
                    String toolInput = "";
                    String toolCallId = "";
                    if (functionCalling != null) {
                        toolCalls = functionCalling.handle(tmpModelTensorOutput, parameters);
                        // TODO: support multiple tool calls here
                        if (!toolCalls.isEmpty()) {
                            toolName = toolCalls.getFirst().get("tool_name");
                            toolInput = toolCalls.getFirst().get("tool_input");
                            toolCallId = toolCalls.getFirst().get("tool_call_id");
                        }
                    } else {
                        String toolCallsPath = parameters.get(TOOL_CALLS_PATH);
                        if (toolCallsPath.startsWith("_llm_response.")) {
                            Map<String, Object> llmResponse = StringUtils.fromJson(response.toString(), RESPONSE_FIELD);
                            toolCalls = JsonPath.read(llmResponse, toolCallsPath.substring("_llm_response.".length()));
                        } else {
                            toolCalls = JsonPath.read(dataAsMap, toolCallsPath);
                        }
                        if (!toolCalls.isEmpty()) {
                            toolName = JsonPath.read(toolCalls.get(0), parameters.get(TOOL_CALLS_TOOL_NAME));
                            toolInput = StringUtils.toJson(JsonPath.read(toolCalls.get(0), parameters.get(TOOL_CALLS_TOOL_INPUT)));
                            toolCallId = JsonPath.read(toolCalls.get(0), parameters.get(TOOL_CALL_ID_PATH));
                        }
                    }
                    String toolCallsMsgPath = parameters.get(INTERACTION_TEMPLATE_ASSISTANT_TOOL_CALLS_PATH);
                    String toolCallsMsgExcludePath = parameters.get(INTERACTION_TEMPLATE_ASSISTANT_TOOL_CALLS_EXCLUDE_PATH);
                    if (toolCallsMsgPath != null) {
                        Map<String, ?> workingDataAsMap = dataAsMap;
                        if (toolCallsMsgExcludePath != null) {
                            workingDataAsMap = removeJsonPath(dataAsMap, toolCallsMsgExcludePath, false);
                        }
                        if (functionCalling != null) {
                            workingDataAsMap = functionCalling.filterToFirstToolCall(workingDataAsMap, parameters);
                        }
                        Object toolCallsMsg = JsonPath.read(workingDataAsMap, toolCallsMsgPath);
                        interactions.add(StringUtils.toJson(toolCallsMsg));
                    } else {
                        interactions
                            .add(
                                substitute(
                                    parameters.get(INTERACTION_TEMPLATE_ASSISTANT_TOOL_CALLS),
                                    Map.of("tool_calls", StringUtils.toJson(toolCalls)),
                                    INTERACTIONS_PREFIX
                                )
                            );
                    }
                    modelOutput.put(THOUGHT, "");
                    modelOutput.put(ACTION, toolName);
                    modelOutput.put(ACTION_INPUT, toolInput);
                    modelOutput.put(TOOL_CALL_ID, toolCallId);
                } catch (PathNotFoundException e) {
                    if (StringUtils.isJson(response.toString())) {
                        Map<String, Object> llmResponse = StringUtils.fromJson(response.toString(), RESPONSE_FIELD);
                        modelOutput.put(FINAL_ANSWER, StringUtils.toJson(postFilterFinalAnswer(parameters, llmResponse)));
                    } else {
                        modelOutput.put(FINAL_ANSWER, StringUtils.toJson(response));
                    }
                }
            } else {
                if (StringUtils.isJson(response.toString())) {
                    Map<String, Object> llmResponse = StringUtils.fromJson(response.toString(), RESPONSE_FIELD);
                    modelOutput.put(FINAL_ANSWER, StringUtils.toJson(postFilterFinalAnswer(parameters, llmResponse)));
                } else {
                    modelOutput.put(FINAL_ANSWER, StringUtils.toJson(response));
                }

            }
        } else {
            extractParams(modelOutput, dataAsMap, THOUGHT);
            extractParams(modelOutput, dataAsMap, ACTION);
            extractParams(modelOutput, dataAsMap, ACTION_INPUT);
            extractParams(modelOutput, dataAsMap, FINAL_ANSWER);
            try {
                modelOutput.put(THOUGHT_RESPONSE, StringUtils.toJson(dataAsMap));
            } catch (Exception e) {
                log.warn("Failed to parse model response", e);
            }
        }
        String action = modelOutput.get(ACTION);
        if (action != null) {
            String matchedTool = getMatchedTool(inputTools, action);
            if (matchedTool != null) {
                modelOutput.put(ACTION, matchedTool);
            } else {
                modelOutput.remove(ACTION);
            }
        }
        if (!modelOutput.containsKey(ACTION) && !modelOutput.containsKey(FINAL_ANSWER)) {
            modelOutput.put(FINAL_ANSWER, modelOutput.get(THOUGHT_RESPONSE));
        }
        return modelOutput;
    }

    private static String postFilterFinalAnswer(Map<String, String> parameters, Map<String, Object> llmResponse) {
        String filter = parameters.get(LLM_FINAL_RESPONSE_POST_FILTER);
        if (filter != null) {
            return StringUtils.toJson(JsonPath.read(llmResponse, filter));
        }
        return StringUtils.toJson(llmResponse);
    }

    public static Map<String, ?> removeJsonPath(Map<String, ?> json, String excludePaths, boolean inPlace) {
        Type listType = new TypeToken<List<String>>() {
        }.getType();
        List<String> excludedPath = gson.fromJson(excludePaths, listType);
        return removeJsonPath(json, excludedPath, inPlace);
    }

    public static Map<String, ?> removeJsonPath(Map<String, ?> json, List<String> excludePaths, boolean inPlace) {

        if (json == null || excludePaths == null || excludePaths.isEmpty()) {
            return json;
        }
        if (inPlace) {
            DocumentContext context = JsonPath.parse(json);
            for (String path : excludePaths) {
                try {
                    context.delete(path);
                } catch (PathNotFoundException e) {
                    log.warn("can't find path: {}", path);
                }
            }
            return json;
        } else {
            Map<String, Object> copy = StringUtils.fromJson(gson.toJson(json), RESPONSE_FIELD);
            DocumentContext context = JsonPath.parse(copy);
            for (String path : excludePaths) {
                try {
                    context.delete(path);
                } catch (PathNotFoundException e) {
                    log.warn("can't find path: {}", path);
                }
            }
            return context.json();
        }
    }

    public static String substitute(String template, Map<String, String> params, String prefix) {
        StringSubstitutor substitutor = new StringSubstitutor(params, prefix, "}");
        return substitutor.replace(template);
    }

    public static String getMatchedTool(Collection<String> tools, String action) {
        for (String tool : tools) {
            if (action.toLowerCase(Locale.ROOT).contains(tool.toLowerCase(Locale.ROOT))) {
                return tool;
            }
        }
        return null;
    }

    public static void extractParams(Map<String, String> modelOutput, Map<String, ?> dataAsMap, String paramName) {
        if (dataAsMap.containsKey(paramName)) {
            modelOutput.put(paramName, toJson(dataAsMap.get(paramName)));
        }
    }

    public static String extractModelResponseJson(String text, List<String> llmResponsePatterns) {
        if (text.contains("```json")) {
            text = text.substring(text.indexOf("```json") + "```json".length());
            if (text.contains("```")) {
                text = text.substring(0, text.lastIndexOf("```"));
            }
        }
        text = text.trim();
        if (isJson(text)) {
            return text;
        }
        String matchedPart = null;
        if (llmResponsePatterns != null) {
            matchedPart = findMatchedPart(text, llmResponsePatterns);
            if (matchedPart != null) {
                return matchedPart;
            }
        }
        matchedPart = findMatchedPart(text, MODEL_RESPONSE_PATTERNS);
        if (matchedPart != null) {
            return matchedPart;
        }
        throw new IllegalArgumentException("Model output is invalid");
    }

    public static void parseThoughtResponse(Map<String, String> modelOutput, String thoughtResponse) {
        if (thoughtResponse != null) {
            if (isJson(thoughtResponse)) {
                modelOutput.putAll(getParameterMap(gson.fromJson(thoughtResponse, Map.class)));
            } else {// sometimes LLM return invalid json response
                String thought = extractThought(thoughtResponse);
                String action = extractAction(thoughtResponse);
                String actionInput = extractActionInput(thoughtResponse);
                String finalAnswer = extractFinalAnswer(thoughtResponse);
                if (thought != null) {
                    modelOutput.put(THOUGHT, thought);
                }
                if (action != null) {
                    modelOutput.put(ACTION, action);
                }
                if (actionInput != null) {
                    modelOutput.put(ACTION_INPUT, actionInput);
                }
                if (finalAnswer != null) {
                    modelOutput.put(FINAL_ANSWER, finalAnswer);
                }
            }
        }
    }

    public static String extractFinalAnswer(String text) {
        String result = null;
        if (text.contains("\"final_answer\"")) {
            String pattern = "\"final_answer\"\\s*:\\s*\"(.*)\"";
            Pattern jsonBlockPattern = Pattern.compile(pattern, Pattern.DOTALL);
            Matcher jsonBlockMatcher = jsonBlockPattern.matcher(text);
            if (jsonBlockMatcher.find()) {
                result = jsonBlockMatcher.group(1);
            }
        }
        return result;
    }

    public static String extractThought(String text) {
        String result = null;
        if (text.contains("\"thought\"")) {
            String pattern = "\"thought\"\\s*:\\s*\"(.*?)\"\\s*,\\s*[\"final_answer\"|\"action\"]";
            Pattern jsonBlockPattern = Pattern.compile(pattern, Pattern.DOTALL);
            Matcher jsonBlockMatcher = jsonBlockPattern.matcher(text);
            if (jsonBlockMatcher.find()) {
                result = jsonBlockMatcher.group(1);
            }
        }
        return result;
    }

    public static String extractAction(String text) {
        String result = null;
        if (text.contains("\"action\"")) {
            String pattern = "\"action\"\\s*:\\s*\"(.*?)(?:\"action_input\"|$)";
            Pattern jsonBlockPattern = Pattern.compile(pattern, Pattern.DOTALL);
            Matcher jsonBlockMatcher = jsonBlockPattern.matcher(text);
            if (jsonBlockMatcher.find()) {
                result = jsonBlockMatcher.group(1);
            }
        }
        return result;
    }

    public static String extractActionInput(String text) {
        String result = null;
        if (text.contains("\"action_input\"")) {
            String pattern = "\"action_input\"\\s*:\\s*\"((?:[^\\\"]|\\\")*)\"";
            Pattern jsonBlockPattern = Pattern.compile(pattern, Pattern.DOTALL); // Add Pattern.DOTALL to match across newlines
            Matcher jsonBlockMatcher = jsonBlockPattern.matcher(text);
            if (jsonBlockMatcher.find()) {
                result = jsonBlockMatcher.group(1);
                result = result.replace("\\\"", "\"");
            }
        }
        return result;
    }

    public static String findMatchedPart(String text, List<String> patternList) {
        for (String p : patternList) {
            Pattern pattern = Pattern.compile(p);
            Matcher matcher = pattern.matcher(text);
            if (matcher.find()) {
                return matcher.group();
            }
        }
        return null;
    }

    @SuppressWarnings("removal")
    public static String outputToOutputString(Object output) throws PrivilegedActionException {
        String outputString;
        if (output instanceof ModelTensorOutput) {
            ModelTensor outputModel = ((ModelTensorOutput) output).getMlModelOutputs().get(0).getMlModelTensors().get(0);
            if (outputModel.getDataAsMap() != null) {
                outputString = AccessController
                    .doPrivileged((PrivilegedExceptionAction<String>) () -> gson.toJson(outputModel.getDataAsMap()));
            } else {
                outputString = outputModel.getResult();
            }
        } else if (output instanceof String) {
            outputString = (String) output;
        } else {
            outputString = AccessController.doPrivileged((PrivilegedExceptionAction<String>) () -> gson.toJson(output));
        }
        return outputString;
    }

    public static int getMessageHistoryLimit(Map<String, String> params) {
        String messageHistoryLimitStr = params.get(MESSAGE_HISTORY_LIMIT);
        return messageHistoryLimitStr != null ? Integer.parseInt(messageHistoryLimitStr) : LAST_N_INTERACTIONS;
    }

    /**
     * Sanitizes memory parameters for logging by redacting sensitive credential data.
     *
     * @param params The memory parameters map that may contain sensitive data
     * @return A copy of the map with credential fields redacted, or null if input is null
     */
    public static Map<String, Object> sanitizeForLogging(Map<String, Object> params) {
        if (params == null) {
            return null;
        }
        Map<String, Object> sanitized = new HashMap<>(params);
        if (sanitized.containsKey(CREDENTIAL_FIELD)) {
            sanitized.put(CREDENTIAL_FIELD, "[REDACTED]");
        }
        return sanitized;
    }

    public static List<MLToolSpec> getMlToolSpecs(MLAgent mlAgent, Map<String, String> params) {
        String selectedToolsStr = params.get(SELECTED_TOOLS);
        List<MLToolSpec> toolSpecs = new ArrayList<>();
        List<MLToolSpec> mlToolSpecs = mlAgent.getTools();
        if (mlToolSpecs != null) {
            toolSpecs.addAll(mlToolSpecs);
        }
        if (!Strings.isEmpty(selectedToolsStr)) {
            List<String> selectedTools = gson.fromJson(selectedToolsStr, List.class);
            Map<String, MLToolSpec> toolNameSpecMap = new HashMap<>();
            for (MLToolSpec toolSpec : toolSpecs) {
                toolNameSpecMap.put(getToolName(toolSpec), toolSpec);
            }
            List<MLToolSpec> selectedToolSpecs = new ArrayList<>();
            for (String tool : selectedTools) {
                if (toolNameSpecMap.containsKey(tool)) {
                    selectedToolSpecs.add(toolNameSpecMap.get(tool));
                }
            }
            toolSpecs = selectedToolSpecs;
        }
        return toolSpecs;
    }

    public static void resolveFlowToolSpecsWithMcpValidation(
        MLAgent mlAgent,
        Map<String, String> params,
        Client client,
        SdkClient sdkClient,
        Encryptor encryptor,
        ActionListener<List<MLToolSpec>> listener
    ) {
        List<MLToolSpec> configuredToolSpecs = getMlToolSpecs(mlAgent, params);
        if (configuredToolSpecs == null || configuredToolSpecs.isEmpty()) {
            listener.onResponse(Collections.emptyList());
            return;
        }
        boolean hasMcpTool = configuredToolSpecs
            .stream()
            .anyMatch(toolSpec -> McpSseTool.TYPE.equals(toolSpec.getType()) || McpStreamableHttpTool.TYPE.equals(toolSpec.getType()));
        if (!hasMcpTool) {
            listener.onResponse(configuredToolSpecs);
            return;
        }
        getMcpToolSpecs(mlAgent, client, sdkClient, encryptor, ActionListener.wrap(mcpToolSpecs -> {
            // If several connectors expose a tool with the same name, it picks the first one from the
            // configured mcp connectors.
            Map<String, MLToolSpec> mcpToolSpecMap = mcpToolSpecs
                .stream()
                .filter(spec -> spec.getName() != null)
                .collect(Collectors.toMap(MLToolSpec::getName, spec -> spec, (firstSpec, ignoredDuplicate) -> firstSpec));
            List<MLToolSpec> resolvedSpecs = new ArrayList<>();
            for (MLToolSpec configuredSpec : configuredToolSpecs) {
                if (!McpSseTool.TYPE.equals(configuredSpec.getType()) && !McpStreamableHttpTool.TYPE.equals(configuredSpec.getType())) {
                    resolvedSpecs.add(configuredSpec);
                } else {
                    String configuredToolName = getToolName(configuredSpec);
                    MLToolSpec mcpSpec = mcpToolSpecMap.get(configuredToolName);
                    if (mcpSpec == null) {
                        listener
                            .onFailure(
                                new IllegalArgumentException(
                                    "MCP tool ["
                                        + configuredToolName
                                        + "] configured in agent is not available in the MCP connector(s). "
                                        + "Check connector configuration or MCP server logs."
                                )
                            );
                        return;
                    }
                    // Layer agent configuration on top of the connector-fetched MCP tool definition:
                    // - description: configured value wins when non-empty, else remote
                    // - attributes, runtime_resources: merged with configured values winning on key collision;
                    // connector-injected runtime keys (e.g. mcp_sync_client) cannot be overridden in agent JSON
                    Map<String, Object> mergedRuntimeResources = new HashMap<>();
                    if (mcpSpec.getRuntimeResources() != null) {
                        mergedRuntimeResources.putAll(mcpSpec.getRuntimeResources());
                    }
                    if (configuredSpec.getRuntimeResources() != null) {
                        for (Map.Entry<String, Object> entry : configuredSpec.getRuntimeResources().entrySet()) {
                            if (!MCP_SYSTEM_RUNTIME_RESOURCE_KEYS.contains(entry.getKey())) {
                                mergedRuntimeResources.put(entry.getKey(), entry.getValue());
                            }
                        }
                    }
                    Map<String, String> mergedAttributes = new HashMap<>();
                    if (mcpSpec.getAttributes() != null) {
                        mergedAttributes.putAll(mcpSpec.getAttributes());
                    }
                    if (configuredSpec.getAttributes() != null) {
                        mergedAttributes.putAll(configuredSpec.getAttributes());
                    }
                    MLToolSpec resolved = configuredSpec
                        .toBuilder()
                        .description(
                            Strings.isNullOrEmpty(configuredSpec.getDescription())
                                ? mcpSpec.getDescription()
                                : configuredSpec.getDescription()
                        )
                        .attributes(mergedAttributes)
                        .runtimeResources(mergedRuntimeResources.isEmpty() ? null : mergedRuntimeResources)
                        .build();
                    resolvedSpecs.add(resolved);
                }
            }
            listener.onResponse(resolvedSpecs);
        }, listener::onFailure));
    }

    public static void getMcpToolSpecs(
        MLAgent mlAgent,
        Client client,
        SdkClient sdkClient,
        Encryptor encryptor,
        ActionListener<List<MLToolSpec>> finalListener
    ) {
        // Not ActionListener.wrap: a throw from the caller's onResponse would also reach its onFailure, running its fallback again.
        loadMcpToolSpecs(mlAgent, client, sdkClient, encryptor, false, new ActionListener<>() {
            @Override
            public void onResponse(McpToolLoadResult result) {
                finalListener.onResponse(result.getToolSpecs());
            }

            @Override
            public void onFailure(Exception e) {
                finalListener.onFailure(e);
            }
        });
    }

    /**
     * Like {@link #getMcpToolSpecs}, but also reports which MCP connectors failed and why.
     * Connector failures are carried in the result, not sent to onFailure.
     */
    public static void getMcpToolSpecsWithFailures(
        MLAgent mlAgent,
        Client client,
        SdkClient sdkClient,
        Encryptor encryptor,
        ActionListener<McpToolLoadResult> listener
    ) {
        loadMcpToolSpecs(mlAgent, client, sdkClient, encryptor, true, listener);
    }

    /**
     * Some connectors failing is tolerated, as before. If every connector failed and the agent has
     * no other tools, the run fails instead of letting the model answer with no tools: with the failures'
     * shared 4xx status when each is a client or configuration error (such as a deleted connector), 400 if
     * their 4xx statuses differ, else 502.
     *
     * @return the exception to fail the run with, or null to continue
     */
    public static Exception mcpLoadFailure(McpToolLoadResult result, boolean noOtherTools, String agentId) {
        Map<String, McpConnectorFailure> failed = result.getFailedConnectors();
        if (failed.isEmpty()) {
            return null;
        }
        String failures = describeFailures(failed, true);
        if (result.allConnectorsFailed() && noOtherTools) {
            log
                .error(
                    "No MCP connector could be loaded and the agent has no other tools; failing the run. agentId={}, {}",
                    agentId,
                    failures
                );
            // A missing or non-MCP connector keeps its message, which names only the connector id. Causes from the
            // remote MCP call are reduced to their type and status: they can name internal hosts. The log above has them.
            return new OpenSearchStatusException(
                "None of the agent's MCP connectors could be loaded, and it has no other tools. Failed connectors: "
                    + describeFailures(failed, false),
                mcpRunFailureStatus(failed.values())
            );
        }
        log
            .warn(
                "Some MCP connectors failed to load; continuing with the tools that did. agentId={}, failed {} of {}: {}",
                agentId,
                result.getFailedConnectorsCount(),
                result.getConfiguredConnectorsCount(),
                failures
            );
        return null;
    }

    /** The failures' status if they all share one 4xx status, 400 if they are all other 4xx, else 502. */
    private static RestStatus mcpRunFailureStatus(Collection<McpConnectorFailure> failures) {
        if (!failures.stream().allMatch(McpConnectorFailure::isClientError)) {
            return RestStatus.BAD_GATEWAY;
        }
        Set<RestStatus> statuses = failures.stream().map(McpConnectorFailure::getStatus).collect(Collectors.toSet());
        return statuses.size() == 1 ? statuses.iterator().next() : RestStatus.BAD_REQUEST;
    }

    /**
     * "id (cause)" per failed connector, sorted by id.
     *
     * @param withMessages true for the full "ExceptionType: message" cause, false for what the caller may see: the
     *                     message of a missing or non-MCP connector, else the exception type (and status for a 4xx)
     */
    private static String describeFailures(Map<String, McpConnectorFailure> failedConnectors, boolean withMessages) {
        return new TreeMap<>(failedConnectors)
            .entrySet()
            .stream()
            .map(entry -> entry.getKey() + " (" + describeFailure(entry.getValue(), withMessages) + ")")
            .collect(Collectors.joining(", "));
    }

    private static String describeFailure(McpConnectorFailure failure, boolean withMessage) {
        if (withMessage) {
            return failure.toString();
        }
        if (failure.isMessageReturnable()) {
            return failure.getMessage() + ", " + failure.getStatus().getStatus();
        }
        return failure.isClientError() ? failure.getType() + ", " + failure.getStatus().getStatus() : failure.getType();
    }

    /**
     * @param propagateConnectorFailures when true, a connector that isn't an MCP connector, or that
     *                                   fails synchronously, counts as failed instead of contributing no tools
     */
    private static void loadMcpToolSpecs(
        MLAgent mlAgent,
        Client client,
        SdkClient sdkClient,
        Encryptor encryptor,
        boolean propagateConnectorFailures,
        ActionListener<McpToolLoadResult> finalListener
    ) {
        String tenantId = mlAgent.getTenantId();

        String mcpConnectorConfigJSON = (mlAgent.getParameters() != null) ? mlAgent.getParameters().get(MCP_CONNECTORS_FIELD) : null;
        Type listType = new TypeToken<List<Map<String, Object>>>() {
        }.getType();
        List<Map<String, Object>> mcpConnectorConfigs = mcpConnectorConfigJSON == null
            ? null
            : gson.fromJson(mcpConnectorConfigJSON, listType);
        // No MCP connectors (no config, "null" or "[]"): an empty result. The loop below would never complete for an empty list.
        if (mcpConnectorConfigs == null || mcpConnectorConfigs.isEmpty()) {
            finalListener.onResponse(new McpToolLoadResult(Collections.emptyList(), 0, 0, Map.of()));
            return;
        }

        // Use AtomicInteger to track completion of all async operations
        AtomicInteger remainingConnectors = new AtomicInteger(mcpConnectorConfigs.size());
        List<MLToolSpec> finalToolSpecs = Collections.synchronizedList(new ArrayList<>());
        boolean isLogWarnEnabled = log.isWarnEnabled();
        Map<String, List<String>> toolNameToConnectorIds = isLogWarnEnabled ? new ConcurrentHashMap<>() : null;
        Map<String, McpConnectorFailure> failedConnectors = new ConcurrentHashMap<>();
        AtomicInteger failedConnectorsCount = new AtomicInteger();
        BiConsumer<String, Throwable> recordFailure = (connectorId, cause) -> {
            failedConnectorsCount.incrementAndGet();
            failedConnectors.put(String.valueOf(connectorId), McpConnectorFailure.of(cause));
        };
        // Copies: the result stays as it was at completion, whatever the connector callbacks do afterwards.
        Runnable onAllDone = () -> finalListener
            .onResponse(
                new McpToolLoadResult(
                    new ArrayList<>(finalToolSpecs),
                    mcpConnectorConfigs.size(),
                    failedConnectorsCount.get(),
                    Map.copyOf(failedConnectors)
                )
            );

        // We make multiple Async calls in for loop, which happen in parallel
        for (Map<String, Object> mcpConnectorConfig : mcpConnectorConfigs) {
            String connectorId = (String) mcpConnectorConfig.get(MCP_CONNECTOR_ID_FIELD);
            List<String> toolFilters = (List<String>) mcpConnectorConfig.get(TOOL_FILTERS_FIELD);
            Map<String, String> toolDescriptionOverrides = toStringMap(mcpConnectorConfig.get(TOOL_DESCRIPTIONS_FIELD));

            try {
                getMCPToolSpecsFromConnector(connectorId, tenantId, sdkClient, client, encryptor, ActionListener.wrap(mcpToolspecs -> {
                    try {
                        List<MLToolSpec> filteredTools;
                        if (toolFilters == null || toolFilters.isEmpty()) {
                            filteredTools = mcpToolspecs
                                .stream()
                                .filter(Objects::nonNull)
                                .map(toolSpec -> applyToolDescriptionOverride(toolSpec, toolDescriptionOverrides))
                                .collect(Collectors.toList());
                        } else {
                            filteredTools = new ArrayList<>();
                            List<Pattern> compiledPatterns = toolFilters.stream().map(Pattern::compile).collect(Collectors.toList());

                            for (MLToolSpec toolSpec : mcpToolspecs) {
                                if (toolSpec != null && toolSpec.getName() != null) {
                                    for (Pattern pattern : compiledPatterns) {
                                        if (pattern.matcher(toolSpec.getName()).matches()) {
                                            filteredTools.add(applyToolDescriptionOverride(toolSpec, toolDescriptionOverrides));
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                        warnUnusedToolDescriptionOverrides(connectorId, toolDescriptionOverrides, mcpToolspecs, filteredTools);
                        if (isLogWarnEnabled) {
                            recordMcpToolNamesForConnector(toolNameToConnectorIds, connectorId, filteredTools);
                        }
                        finalToolSpecs.addAll(filteredTools);
                    } catch (Throwable t) {
                        log.error("Error post-processing MCP tool specs for connector: " + connectorId, t);
                        recordFailure.accept(connectorId, t);
                    } finally {
                        completeIfLast(remainingConnectors, toolNameToConnectorIds, onAllDone);
                    }
                }, e -> {
                    log.error("Failed to load tools from MCP connector: " + connectorId, e);
                    recordFailure.accept(connectorId, e);
                    completeIfLast(remainingConnectors, toolNameToConnectorIds, onAllDone);
                }), propagateConnectorFailures);
            } catch (Throwable t) {
                // Catch synchronous throws (including Errors) so one bad connector can't strand the counter.
                log.error("Synchronous failure initiating MCP tool spec lookup for connector: " + connectorId, t);
                recordFailure.accept(connectorId, t);
                completeIfLast(remainingConnectors, toolNameToConnectorIds, onAllDone);
            }
        }
    }

    private static void recordMcpToolNamesForConnector(
        Map<String, List<String>> toolNameToConnectorIds,
        String connectorId,
        List<MLToolSpec> connectorTools
    ) {
        for (MLToolSpec toolSpec : connectorTools) {
            if (toolSpec.getName() != null) {
                toolNameToConnectorIds
                    .computeIfAbsent(toolSpec.getName(), arg -> Collections.synchronizedList(new ArrayList<>()))
                    .add(connectorId);
            }
        }
    }

    // Guarantees the final listener fires exactly once; every code path decrements via try/finally.
    private static void completeIfLast(
        AtomicInteger remainingConnectors,
        Map<String, List<String>> toolNameToConnectorIds,
        Runnable onAllDone
    ) {
        if (remainingConnectors.decrementAndGet() == 0) {
            if (toolNameToConnectorIds != null) {
                warnOnDuplicateMcpToolNames(toolNameToConnectorIds);
            }
            onAllDone.run();
        }
    }

    private static void warnOnDuplicateMcpToolNames(Map<String, List<String>> toolNameToConnectorIds) {
        if (!log.isWarnEnabled()) {
            return;
        }
        for (Map.Entry<String, List<String>> entry : toolNameToConnectorIds.entrySet()) {
            if (entry.getValue().size() > 1) {
                log
                    .warn(
                        "MCP tool name [{}] is exposed by multiple connectors {}. "
                            + "Only one definition will be used; disambiguate via tool_filters or rename the tool on one connector.",
                        entry.getKey(),
                        entry.getValue()
                    );
            }
        }
    }

    /**
     * Warns when {@code tool_descriptions} contains keys that do not match any tool returned for the connector.
     */
    private static void warnUnusedToolDescriptionOverrides(
        String connectorId,
        Map<String, String> toolDescriptionOverrides,
        List<MLToolSpec> connectorTools,
        List<MLToolSpec> filteredTools
    ) {
        if (!log.isWarnEnabled()) {
            return;
        }
        if (toolDescriptionOverrides == null || toolDescriptionOverrides.isEmpty()) {
            return;
        }
        Set<String> filteredToolNames = toolNamesFromSpecs(filteredTools);
        Set<String> connectorToolNames = toolNamesFromSpecs(connectorTools);
        Set<String> overrideToolNames = toolDescriptionOverrides.keySet();
        for (String overrideToolName : overrideToolNames) {
            if (!filteredToolNames.contains(overrideToolName)) {
                if (connectorToolNames.contains(overrideToolName)) {
                    log
                        .warn(
                            "MCP connector [{}]: tool_descriptions override for [{}] ignored: tool was filtered out by tool_filters",
                            connectorId,
                            overrideToolName
                        );
                } else {
                    log
                        .warn(
                            "MCP connector [{}]: tool_descriptions override for [{}] does not match any tool from this connector; override is ignored",
                            connectorId,
                            overrideToolName
                        );
                }
            }
        }
    }

    private static Set<String> toolNamesFromSpecs(List<MLToolSpec> toolSpecs) {
        if (toolSpecs == null || toolSpecs.isEmpty()) {
            return Collections.emptySet();
        }
        return toolSpecs.stream().filter(Objects::nonNull).map(MLToolSpec::getName).filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private static Map<String, String> toStringMap(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return Collections.emptyMap();
        }
        Map<String, String> merged = new HashMap<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object key = entry.getKey();
                    Object value = entry.getValue();
                    if (key != null && value != null) {
                        String keyStr = key.toString();
                        if (value instanceof String) {
                            String valueStr = (String) value;
                            String previousValue = merged.put(keyStr, valueStr);
                            if (previousValue != null) {
                                log
                                    .warn(
                                        "Duplicate tool_descriptions entry for [{}]: previous value [{}] overridden by [{}]",
                                        keyStr,
                                        previousValue,
                                        valueStr
                                    );
                            }
                        } else {
                            log
                                .warn(
                                    "Tool description override for tool [{}] is non-string type [{}]; override is ignored",
                                    keyStr,
                                    value.getClass().getName()
                                );
                        }
                    }
                }
            }
        }
        return merged;
    }

    private static MLToolSpec applyToolDescriptionOverride(MLToolSpec toolSpec, Map<String, String> toolDescriptionOverrides) {
        if (toolDescriptionOverrides == null || toolDescriptionOverrides.isEmpty() || toolSpec.getName() == null) {
            return toolSpec;
        }
        String overrideDescription = toolDescriptionOverrides.get(toolSpec.getName());
        if (Strings.isNullOrEmpty(overrideDescription)) {
            return toolSpec;
        }
        return toolSpec.toBuilder().description(overrideDescription).build();
    }

    private static void getMCPToolSpecsFromConnector(
        String connectorId,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        Encryptor encryptor,
        ActionListener<List<MLToolSpec>> toolListener
    ) {
        getMCPToolSpecsFromConnector(connectorId, tenantId, sdkClient, client, encryptor, toolListener, false);
    }

    /**
     * Strict version of MCP tool listing for explicit user-facing APIs. This API will propagate the failures to the listener
     *
     * @param connectorId
     * @param tenantId
     * @param sdkClient
     * @param client
     * @param encryptor
     * @param toolListener
     */
    public static void getMCPToolSpecsFromConnectorWithPropagatingFailures(
        String connectorId,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        Encryptor encryptor,
        ActionListener<List<MLToolSpec>> toolListener
    ) {
        getMCPToolSpecsFromConnector(connectorId, tenantId, sdkClient, client, encryptor, toolListener, true);
    }

    private static List<MLToolSpec> listMcpTools(Connector connector, Client client) {
        if (client == null) {
            throw new IllegalArgumentException("Client cannot be null for MCP connector execution");
        }
        // getMCPToolSpecsFromConnector has already rejected anything that isn't one of the two MCP connector types.
        if (connector instanceof McpConnector) {
            McpConnectorExecutor connectorExecutor = MLEngineClassLoader.initInstance(connector.getProtocol(), connector, Connector.class);
            connectorExecutor.setClient(client);
            return connectorExecutor.getMcpToolSpecs();
        }
        McpStreamableHttpConnectorExecutor connectorExecutor = MLEngineClassLoader
            .initInstance(connector.getProtocol(), connector, Connector.class);
        connectorExecutor.setClient(client);
        return connectorExecutor.getMcpToolSpecs();
    }

    private static void getMCPToolSpecsFromConnector(
        String connectorId,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        Encryptor encryptor,
        ActionListener<List<MLToolSpec>> toolListener,
        boolean isPropagatingFailures
    ) {
        getConnector(connectorId, tenantId, sdkClient, client, ActionListener.wrap(connector -> {
            try {
                if (!(connector instanceof McpConnector) && !(connector instanceof McpStreamableHttpConnector)) {
                    String errorMessage = "Connector with ID " + connectorId + NOT_AN_MCP_CONNECTOR_MESSAGE;
                    log.error(errorMessage);
                    if (isPropagatingFailures) {
                        toolListener.onFailure(new OpenSearchStatusException(errorMessage, RestStatus.BAD_REQUEST));
                    } else {
                        toolListener.onResponse(Collections.emptyList());
                    }
                    return;
                }
                // Not ActionListener.wrap: it would report a tool-listing failure as a decrypt failure.
                ActionListener<Boolean> decryptSuccessfulListener = new ActionListener<>() {
                    @Override
                    public void onResponse(Boolean decrypted) {
                        List<MLToolSpec> mcpToolSpecs;
                        try {
                            mcpToolSpecs = listMcpTools(connector, client);
                        } catch (Throwable t) {
                            // Throwable, not Exception: ServiceConfigurationError would otherwise stall the async chain.
                            log.error("Failed to list tools from MCP connector: " + connectorId, t);
                            toolListener
                                .onFailure(
                                    t instanceof Exception
                                        ? (Exception) t
                                        : new RuntimeException("Failed to list tools from MCP connector: " + connectorId, t)
                                );
                            return;
                        }
                        toolListener.onResponse(mcpToolSpecs);
                    }

                    @Override
                    public void onFailure(Exception e) {
                        log.error("Failed to decrypt credentials in MCP connector: " + connectorId, e);
                        toolListener.onFailure(e);
                    }
                };
                connector.decrypt("", encryptor::decrypt, tenantId, decryptSuccessfulListener);
            } catch (Throwable t) {
                // Throwable, not Exception: ServiceConfigurationError would otherwise stall the async chain.
                log.error("Error retrieving MCP tool specs from connector: " + connectorId, t);
                if (isPropagatingFailures) {
                    if (t instanceof Exception) {
                        toolListener.onFailure((Exception) t);
                    } else {
                        toolListener.onFailure(new RuntimeException("Error retrieving MCP tool specs from connector: " + connectorId, t));
                    }
                } else {
                    toolListener.onResponse(Collections.emptyList());
                }
            }
        }, e -> {
            log.error("Failed to get connector for MCP tool specs, connectorId=" + connectorId, e);
            if (isPropagatingFailures) {
                toolListener.onFailure(e);
            } else {
                toolListener.onResponse(Collections.emptyList());
            }
        }));

    }

    public static void getConnector(
        String connectorId,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        ActionListener<Connector> listener
    ) {
        GetDataObjectRequest getDataObjectRequest = GetDataObjectRequest
            .builder()
            .index(ML_CONNECTOR_INDEX)
            .id(connectorId)
            .tenantId(tenantId)
            .build();

        try (ThreadContext.StoredContext ctx = client.threadPool().getThreadContext().stashContext()) {
            sdkClient.getDataObjectAsync(getDataObjectRequest).whenComplete((r, throwable) -> {
                log.debug("Completed Get Connector Request, id:{}", connectorId);
                ctx.restore();
                if (throwable != null) {
                    Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                    if (ExceptionsHelper.unwrap(cause, IndexNotFoundException.class) != null) {
                        log.error("Failed to get connector index", cause);
                        listener.onFailure(new OpenSearchStatusException(CONNECTOR_NOT_FOUND_MESSAGE, RestStatus.NOT_FOUND));
                    } else {
                        log.error("Failed to get ML connector {}", connectorId, cause);
                        listener.onFailure(cause);
                    }
                } else {
                    try {
                        GetResponse gr = r.parser() == null ? null : GetResponse.fromXContent(r.parser());
                        if (gr != null && gr.isExists()) {
                            try (
                                XContentParser parser = createXContentParserFromRegistry(
                                    NamedXContentRegistry.EMPTY,
                                    gr.getSourceAsBytesRef()
                                )
                            ) {
                                ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                                Connector connector = Connector.createConnector(parser);
                                listener.onResponse(connector);
                            } catch (Exception e) {
                                log.error("Failed to parse connector:{}", connectorId);
                                listener.onFailure(e);
                            }
                        } else {
                            listener
                                .onFailure(
                                    new OpenSearchStatusException(CONNECTOR_NOT_FOUND_MESSAGE + ":" + connectorId, RestStatus.NOT_FOUND)
                                );
                        }
                    } catch (Exception e) {
                        listener.onFailure(e);
                    }
                }
            });
        }
    }

    public static XContentParser createXContentParserFromRegistry(NamedXContentRegistry xContentRegistry, BytesReference bytesReference)
        throws IOException {
        return XContentHelper.createParser(xContentRegistry, LoggingDeprecationHandler.INSTANCE, bytesReference, XContentType.JSON);
    }

    public static void createTools(
        Map<String, Tool.Factory> toolFactories,
        Map<String, String> params,
        List<MLToolSpec> toolSpecs,
        Map<String, Tool> tools,
        Map<String, MLToolSpec> toolSpecMap,
        MLAgent mlAgent
    ) {
        if (toolSpecs == null) {
            return;
        }
        // Add agent's model_id for tools that may need it like QPT
        if (mlAgent.getLlm() != null && mlAgent.getLlm().getModelId() != null) {
            params.put(AGENT_LLM_MODEL_ID, mlAgent.getLlm().getModelId());
        }
        for (MLToolSpec toolSpec : toolSpecs) {
            Map<String, String> toolParams = buildToolParameters(params, toolSpec, mlAgent.getTenantId());
            Tool tool = createTool(toolFactories, toolParams, toolSpec);
            tools.put(tool.getName(), tool);
            if (toolSpec.getAttributes() != null) {
                if (tool.getAttributes() == null) {
                    Map<String, Object> attributes = new HashMap<>();
                    attributes.putAll(toolSpec.getAttributes());
                    tool.setAttributes(attributes);
                } else {
                    tool.getAttributes().putAll(toolSpec.getAttributes());
                }
            }
            toolSpecMap.put(tool.getName(), toolSpec);
        }
    }

    public static Map<String, String> constructToolParams(
        Map<String, Tool> tools,
        Map<String, MLToolSpec> toolSpecMap,
        String question,
        AtomicReference<String> lastActionInput,
        String action,
        String actionInput
    ) {
        Map<String, String> toolParams = new HashMap<>();
        Map<String, String> toolSpecParams = toolSpecMap.get(action).getParameters();
        Map<String, String> toolSpecConfigMap = toolSpecMap.get(action).getConfigMap();
        MLToolSpec toolSpec = toolSpecMap.get(action);
        if (toolSpecParams != null) {
            toolParams.putAll(toolSpecParams);
            for (String key : toolSpecParams.keySet()) {
                String toolNamePrefix = getToolName(toolSpec) + ".";
                if (key.startsWith(toolNamePrefix)) {
                    toolParams.put(key.replace(toolNamePrefix, ""), toolSpecParams.get(key));
                }
            }
        }
        if (toolSpecConfigMap != null) {
            toolParams.putAll(toolSpecConfigMap);
        }
        toolParams.put(LLM_GEN_INPUT, actionInput);
        if (isJson(actionInput)) {
            Map<String, String> params = getParameterMap(gson.fromJson(actionInput, Map.class));
            toolParams.putAll(params);
        }
        if (tools.get(action).useOriginalInput()) {
            toolParams.put("input", question);
            lastActionInput.set(question);
        } else if (toolSpecConfigMap != null && toolSpecConfigMap.containsKey("input")) {
            String input = toolSpecConfigMap.get("input");
            StringSubstitutor substitutor = new StringSubstitutor(toolParams, "${parameters.", "}");
            input = substitutor.replace(input);
            toolParams.put("input", input);
            if (isJson(input)) {
                Map<String, String> params = getParameterMap(gson.fromJson(input, Map.class));
                toolParams.putAll(params);
            }
        } else {
            if (toolParams.containsKey("input")) {
                String input = toolParams.get("input");
                StringSubstitutor substitutor = new StringSubstitutor(toolParams, "${parameters.", "}");
                input = substitutor.replace(input);
                toolParams.put("input", input);
            } else {
                toolParams.put("input", actionInput);
            }
        }
        return toolParams;
    }

    public static void cleanUpResource(Map<String, Tool> tools) {
        for (Map.Entry<String, Tool> entry : tools.entrySet()) {
            Tool tool = entry.getValue();
            if (tool instanceof McpSseTool) {
                // TODO: make this more general, avoid checking specific tool type
                ((McpSseTool) tool).getMcpSyncClient().closeGracefully();
            } else if (tool instanceof McpStreamableHttpTool) {
                // TODO: make this more general, avoid checking specific tool type
                ((McpStreamableHttpTool) tool).getMcpSyncClient().closeGracefully();
            }
        }
    }

    /**
     * Closes MCP sync clients held in {@link MLToolSpec} runtime resources.
     * @param toolSpecs
     */
    public static void cleanUpResource(List<MLToolSpec> toolSpecs) {
        if (toolSpecs == null || toolSpecs.isEmpty()) {
            return;
        }
        for (MLToolSpec toolSpec : toolSpecs) {
            if (toolSpec != null && toolSpec.getRuntimeResources() != null) {
                Object client = toolSpec.getRuntimeResources().get(MCP_SYNC_CLIENT);
                if (client instanceof McpSyncClient mcpSyncClient) {
                    mcpSyncClient.closeGracefully();
                }
            }
        }
    }

    /**
     * Generates a formatted current date and time string in UTC timezone.
     * 
     * <p>This method returns the current date and time formatted according to the provided pattern.
     * If no format is provided or the format is invalid, it uses the default format:
     * "yyyy-MM-dd'T'HH:mm:ss'Z'" (e.g., "2024-01-15T14:30:00Z").
     * 
     * <p>The method always returns the time in UTC timezone regardless of the system's local timezone.
     * 
     * @param dateFormat The date format pattern to use. Can be null or empty to use the default format.
     *                   Must be a valid {@link java.time.format.DateTimeFormatter} pattern.
     *                   Examples:
     *                   <ul>
     *                     <li>"yyyy-MM-dd HH:mm:ss" → "2024-01-15 14:30:00"</li>
     *                     <li>"EEEE, MMMM d, yyyy 'at' h:mm a z" → "Monday, January 15, 2024 at 2:30 PM UTC"</li>
     *                     <li>"MM/dd/yyyy h:mm a" → "01/15/2024 2:30 PM"</li>
     *                     <li>"yyyy-MM-dd'T'HH:mm:ss'Z'" → "2024-01-15T14:30:00Z"</li>
     *                   </ul>
     * @return A string containing the current date and time prefixed with "Current date and time: ".
     *         If the provided format is invalid, a warning is logged and the default format is used.
     * @see java.time.format.DateTimeFormatter
     * @see java.time.ZoneId
     */
    public static String getCurrentDateTime(String dateFormat) {
        Instant now = Instant.now();
        DateTimeFormatter formatter;

        if (!isBlank(dateFormat)) {
            try {
                formatter = DateTimeFormatter.ofPattern(dateFormat).withZone(UTC_ZONE);
            } catch (IllegalArgumentException e) {
                log.warn("Invalid date format provided: {}. Using default format.", dateFormat);
                formatter = DateTimeFormatter.ofPattern(DEFAULT_DATETIME_FORMAT).withZone(UTC_ZONE);
            }
        } else {
            formatter = DateTimeFormatter.ofPattern(DEFAULT_DATETIME_FORMAT).withZone(UTC_ZONE);
        }

        return DEFAULT_DATETIME_PREFIX + formatter.format(now);
    }

    public static List<String> getToolNames(Map<String, Tool> tools) {
        final List<String> inputTools = new ArrayList<>();
        for (Map.Entry<String, Tool> entry : tools.entrySet()) {
            String toolName = entry.getValue().getName();
            inputTools.add(toolName);
        }
        return inputTools;
    }

    public static Tool createTool(Map<String, Tool.Factory> toolFactories, Map<String, String> executeParams, MLToolSpec toolSpec) {
        if (!toolFactories.containsKey(toolSpec.getType())) {
            throw new IllegalArgumentException("Tool type not found");
        }
        Map<String, Object> toolParams = new HashMap<>();
        toolParams.putAll(executeParams);
        Map<String, Object> runtimeResources = toolSpec.getRuntimeResources();
        if (runtimeResources != null) {
            toolParams.putAll(runtimeResources);
        }
        Tool tool = toolFactories.get(toolSpec.getType()).create(toolParams);
        String toolName = getToolName(toolSpec);
        tool.setName(toolName);

        if (toolSpec.getDescription() != null) {
            tool.setDescription(toolSpec.getDescription());
        }
        if (executeParams.containsKey(toolName + ".description")) {
            tool.setDescription(executeParams.get(toolName + ".description"));
        }

        return tool;
    }

    public static Map<String, Object> createMemoryParams(
        String question,
        String memoryId,
        String appType,
        MLAgent mlAgent,
        Map<String, String> requestParameters
    ) {
        Map<String, Object> memoryParams = new HashMap<>();
        memoryParams.put(ConversationIndexMemory.MEMORY_NAME, question);
        memoryParams.put(ConversationIndexMemory.MEMORY_ID, memoryId);
        memoryParams.put(APP_TYPE, appType);
        MLMemorySpec agentMemory = mlAgent != null ? mlAgent.getMemory() : null;
        if (agentMemory != null) {
            String containerId = agentMemory.getMemoryContainerId();
            if (!Strings.isNullOrEmpty(containerId)) {
                memoryParams.put(MEMORY_CONTAINER_ID_FIELD, containerId);
            }
            memoryParams.put(TENANT_ID_FIELD, mlAgent.getTenantId());
        }
        if (requestParameters != null) {
            // Extract memory_container_id
            String containerId = requestParameters.get(MEMORY_CONTAINER_ID_FIELD);
            if (!Strings.isNullOrEmpty(containerId)) {
                memoryParams.put(MEMORY_CONTAINER_ID_FIELD, containerId);
            }

            // Check if parameters are wrapped in memory_configuration
            // In current implementation, agent memory processing method will be overridden to remote agentic memory
            // if the agent receive the memory config field, no matter what its previous memory type is.
            // In long run, memory configuration should only be expected for remote agentic memory type.
            // TODO: Add a memory type check to restrict memory config to remote agentic memory only
            String memoryConfigStr = requestParameters.get(MEMORY_CONFIGURATION_FIELD);
            if (!Strings.isNullOrEmpty(memoryConfigStr)) {
                // Parse the memory_configuration JSON
                try (
                    XContentParser parser = JsonXContent.jsonXContent
                        .createParser(NamedXContentRegistry.EMPTY, LoggingDeprecationHandler.INSTANCE, memoryConfigStr)
                ) {
                    ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                    Map<String, Object> memoryConfig = parser.map();

                    // Extract endpoint (support both legacy and explicit keys)
                    String endpointParam = (String) memoryConfig.get(ENDPOINT_FIELD);
                    if (Strings.isNullOrEmpty(endpointParam)) {
                        endpointParam = (String) memoryConfig.get(MEMORY_ENDPOINT_FIELD);
                    }
                    if (!Strings.isNullOrEmpty(endpointParam)) {
                        memoryParams.put(ENDPOINT_FIELD, endpointParam);
                    }

                    // Extract region
                    String regionParam = (String) memoryConfig.get(HttpConnector.REGION_FIELD);
                    if (!Strings.isNullOrEmpty(regionParam)) {
                        memoryParams.put(HttpConnector.REGION_FIELD, regionParam);
                    }

                    // Extract credential
                    Object credentialObj = memoryConfig.get(CREDENTIAL_FIELD);
                    if (credentialObj instanceof Map) {
                        Map<String, String> credential = (Map<String, String>) credentialObj;
                        if (!credential.isEmpty()) {
                            memoryParams.put(CREDENTIAL_FIELD, credential);
                        }
                    }

                    // Check for direct roleArn field - if present, override credential map
                    String roleArnParam = (String) memoryConfig.get(ROLE_ARN_FIELD);
                    if (Strings.isNullOrEmpty(roleArnParam)) {
                        roleArnParam = (String) memoryConfig.get(ROLE_ARN_SNAKE_CASE_FIELD);
                    }
                    if (!Strings.isNullOrEmpty(roleArnParam)) {
                        // Override credential with roleArn
                        Map<String, String> roleArnCredential = new HashMap<>();
                        roleArnCredential.put(ROLE_ARN_FIELD, roleArnParam);
                        memoryParams.put(CREDENTIAL_FIELD, roleArnCredential);
                    }

                    // Extract user_id if provided
                    String userIdParam = (String) memoryConfig.get(USER_ID_FIELD);
                    if (!Strings.isNullOrEmpty(userIdParam)) {
                        memoryParams.put(USER_ID_FIELD, userIdParam);
                    }
                } catch (Exception e) {
                    log.error("Failed to parse memory_configuration", e);
                }
            }
            if (mlAgent != null) {
                memoryParams.put(TENANT_ID_FIELD, mlAgent.getTenantId());
            }
        }
        return memoryParams;
    }

    public static List<Map<String, Object>> parseFrontendTools(String aguiTools) {
        List<Map<String, Object>> frontendTools = new ArrayList<>();
        if (aguiTools != null && !aguiTools.isEmpty() && !aguiTools.trim().equals("[]")) {
            try {
                Type listType = new TypeToken<List<Map<String, Object>>>() {
                }.getType();
                List<Map<String, Object>> parsed = gson.fromJson(aguiTools, listType);
                if (parsed != null) {
                    frontendTools.addAll(parsed);
                }
            } catch (Exception e) {
                log.error("Failed to parse frontend tools: {}", e.getMessage());
            }
        }
        return frontendTools;
    }

    public static Map<String, Tool> wrapFrontendToolsAsToolObjects(List<Map<String, Object>> frontendTools) {
        // Ordered, so the tools render into the prompt in the order the client sent them
        Map<String, Tool> wrappedTools = new LinkedHashMap<>();

        for (Map<String, Object> frontendTool : frontendTools) {
            String toolName = (String) frontendTool.get("name");
            String toolDescription = (String) frontendTool.get("description");

            // Create frontend tool object with source marker
            Map<String, Object> toolAttributes = new HashMap<>();
            toolAttributes.put("source", "frontend");
            toolAttributes.put("tool_definition", frontendTool);

            Object parameters = frontendTool.get("parameters");
            if (parameters != null) {
                toolAttributes.put("input_schema", gson.toJson(parameters));
            } else {
                Map<String, Object> emptySchema = Map.of("type", "object", "properties", Map.of());
                toolAttributes.put("input_schema", gson.toJson(emptySchema));
            }

            Tool frontendToolObj = new AGUIFrontendTool(toolName, toolDescription, toolAttributes);
            wrappedTools.put(toolName, frontendToolObj);
        }

        return wrappedTools;
    }

    /**
     * Checks if the agent type in the given parameters is AG_UI.
     *
     * @param parameters The parameters map containing agent type information
     * @return true if the agent type is AG_UI, false otherwise
     */
    public static boolean isAGUIAgent(Map<String, String> parameters) {
        if (parameters == null || !parameters.containsKey(AGENT_TYPE_PARAM)) {
            return false;
        }

        try {
            String agentTypeValue = parameters.get(AGENT_TYPE_PARAM);
            MLAgentType agentType = MLAgentType.from(agentTypeValue);
            return agentType == MLAgentType.AG_UI;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Extract text content from a message's content blocks.
     *
     * @param message The message to extract text from
     * @return The concatenated text content, trimmed
     */
    public static String extractTextFromMessage(Message message) {
        if (message == null || message.getContent() == null) {
            return "";
        }

        StringBuilder textBuilder = new StringBuilder();
        for (ContentBlock block : message.getContent()) {
            if (block.getType() == ContentType.TEXT && block.getText() != null) {
                textBuilder.append(block.getText().trim());
                textBuilder.append("\n");
            }
        }

        return textBuilder.toString().trim();
    }

    /**
     * Extract user-assistant message pairs from a list of structured messages.
     * Processes messages backwards to detect Q&A pairs, skipping trailing user messages,
     * then reverses the result to maintain chronological order.
     *
     * @param messages The list of structured messages to process
     * @param sessionId The session/conversation ID for the pairs
     * @param appType The application type to set on each pair (may be null)
     * @return A list of ConversationIndexMessage pairs in chronological order
     */
    public static List<ConversationIndexMessage> extractMessagePairs(List<Message> messages, String sessionId, String appType) {
        if (messages == null || messages.isEmpty()) {
            return Collections.emptyList();
        }

        List<ConversationIndexMessage> messagePairs = new ArrayList<>();

        StringBuilder userTextBuilder = new StringBuilder();
        StringBuilder assistantTextBuilder = new StringBuilder();
        boolean skippingTrailingUsers = true;
        String currentRole = null;

        for (int i = messages.size() - 1; i >= 0; i--) {
            Message message = messages.get(i);

            if (message == null || message.getRole() == null) {
                continue;
            }

            String role = message.getRole().toLowerCase();

            // Skip non-user/assistant roles
            if (!role.equals("user") && !role.equals("assistant")) {
                continue;
            }

            // Skip trailing user messages
            if (skippingTrailingUsers && role.equals("user")) {
                continue;
            }

            if (skippingTrailingUsers && role.equals("assistant")) {
                skippingTrailingUsers = false;
            }

            // Detect role change from user to assistant (going backwards)
            if (currentRole != null && currentRole.equals("user") && role.equals("assistant")) {
                // Save the accumulated pair
                String userText = userTextBuilder.toString().trim();
                String assistantText = assistantTextBuilder.toString().trim();

                if (!userText.isEmpty() && !assistantText.isEmpty()) {
                    ConversationIndexMessage msg = ConversationIndexMessage
                        .conversationIndexMessageBuilder()
                        .type(appType)
                        .question(userText)
                        .response(assistantText)
                        .finalAnswer(true)
                        .sessionId(sessionId)
                        .build();

                    messagePairs.add(msg);
                }

                // Clear buffers for next pair
                userTextBuilder.setLength(0);
                assistantTextBuilder.setLength(0);
            }

            // Extract text
            String text = extractTextFromMessage(message);

            // Accumulate text based on role (prepending since we're going backwards)
            if (role.equals("user")) {
                if (!text.isEmpty()) {
                    if (userTextBuilder.length() > 0) {
                        userTextBuilder.insert(0, "\n");
                    }
                    userTextBuilder.insert(0, text);
                }
            } else if (role.equals("assistant")) {
                if (!text.isEmpty()) {
                    if (assistantTextBuilder.length() > 0) {
                        assistantTextBuilder.insert(0, "\n");
                    }
                    assistantTextBuilder.insert(0, text);
                }
            }

            currentRole = role;
        }

        // Save any remaining pair
        String userText = userTextBuilder.toString().trim();
        String assistantText = assistantTextBuilder.toString().trim();

        if (!userText.isEmpty() && !assistantText.isEmpty()) {
            ConversationIndexMessage msg = ConversationIndexMessage
                .conversationIndexMessageBuilder()
                .type(appType)
                .question(userText)
                .response(assistantText)
                .finalAnswer(true)
                .sessionId(sessionId)
                .build();

            messagePairs.add(msg);
        }

        // Reverse to maintain chronological order
        Collections.reverse(messagePairs);

        return messagePairs;
    }

    /**
     * Extracts HTTP status code from exception if available.
     * Returns the status code as a string if the exception is an OpenSearchException,
     * otherwise returns "unknown".
     *
     * @param e the exception to extract status code from
     * @return status code as string or "unknown"
     */
    public static String extractStatusCode(Exception e) {
        if (e instanceof OpenSearchException) {
            return String.valueOf(((OpenSearchException) e).status().getStatus());
        }
        return "unknown";
    }

    public static void getModel(
        String modelId,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        NamedXContentRegistry xContentRegistry,
        ActionListener<MLModel> listener
    ) {
        GetDataObjectRequest getDataObjectRequest = GetDataObjectRequest
            .builder()
            .index(ML_MODEL_INDEX)
            .id(modelId)
            .tenantId(tenantId)
            .build();

        try (ThreadContext.StoredContext ctx = client.threadPool().getThreadContext().stashContext()) {
            sdkClient.getDataObjectAsync(getDataObjectRequest).whenComplete((r, throwable) -> {
                log.debug("Completed Get Model Request, id:{}", modelId);
                ctx.restore();
                if (throwable != null) {
                    Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                    if (ExceptionsHelper.unwrap(cause, IndexNotFoundException.class) != null) {
                        log.error("Failed to get model index", cause);
                        listener.onFailure(new OpenSearchStatusException("Failed to find model", RestStatus.NOT_FOUND));
                    } else {
                        log.error("Failed to get ML model {}", modelId, cause);
                        listener.onFailure(cause);
                    }
                } else {
                    try {
                        GetResponse gr = r.parser() == null ? null : GetResponse.fromXContent(r.parser());
                        if (gr != null && gr.isExists()) {
                            try (XContentParser parser = createXContentParserFromRegistry(xContentRegistry, gr.getSourceAsBytesRef())) {
                                ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                                MLModel mlModel = MLModel.parse(parser, null);
                                listener.onResponse(mlModel);
                            } catch (Exception e) {
                                log.error("Failed to parse model:{}", modelId);
                                listener.onFailure(e);
                            }
                        } else {
                            listener.onFailure(new OpenSearchStatusException("Failed to find model:" + modelId, RestStatus.NOT_FOUND));
                        }
                    } catch (Exception e) {
                        listener.onFailure(e);
                    }
                }
            });
        }
    }

    /**
     * Extracts a Long value from a map, handling both Number and String types
     *
     * @param map the map to extract from
     * @param fieldName the field name
     * @return Long value or null if extraction fails
     */
    public static Long getLongValue(Map<String, Object> map, String fieldName) {
        Object value = map.get(fieldName);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * Resolves the model endpoint URL from an MLModel.
     * If the model has an inline connector, uses it directly.
     * If the model has a connector ID, fetches the connector first.
     * Then resolves the endpoint URL using connector parameters.
     *
     * @param mlModel the MLModel to resolve URL from
     * @param tenantId the tenant ID
     * @param sdkClient the SDK client for async operations
     * @param client the OpenSearch client for thread context
     * @param listener the action listener to handle the resolved URL
     */
    public static void resolveModelUrl(
        MLModel mlModel,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        ActionListener<String> listener
    ) {
        // Check if model has inline connector
        if (mlModel.getConnector() != null) {
            try {
                String url = extractUrlFromConnector(mlModel.getConnector());
                listener.onResponse(url);
            } catch (Exception e) {
                log.debug("Failed to resolve URL from inline connector", e);
                listener.onFailure(e);
            }
            return;
        }

        // Check if model has connector ID
        if (mlModel.getConnectorId() != null) {
            getConnector(mlModel.getConnectorId(), tenantId, sdkClient, client, ActionListener.wrap(connector -> {
                try {
                    String url = extractUrlFromConnector(connector);
                    listener.onResponse(url);
                } catch (Exception e) {
                    log.debug("Failed to resolve URL from connector ID", e);
                    listener.onFailure(e);
                }
            }, listener::onFailure));
            return;
        }

        // No connector available
        listener.onFailure(new IllegalStateException("Model has neither connector nor connector ID"));
    }

    /**
     * Extracts the endpoint URL from a connector using its parameters.
     *
     * @param connector the connector to extract URL from
     * @return the resolved endpoint URL
     */
    private static String extractUrlFromConnector(Connector connector) {
        if (connector == null) {
            throw new IllegalArgumentException("Connector cannot be null");
        }

        Map<String, String> parameters = connector.getParameters();
        if (parameters == null) {
            parameters = Map.of();
        }

        // Get the predict endpoint URL
        String endpoint = connector.getActionEndpoint("predict", parameters);
        if (endpoint == null || endpoint.isEmpty()) {
            throw new IllegalStateException("Connector has no predict endpoint");
        }

        return endpoint;
    }

    /**
     * Resolves model metadata (name and URL) for token tracking.
     * Combines getModel + resolveModelUrl into a single call that never fails —
     * always returns best-effort data with fallbacks.
     *
     * @param modelId the model ID
     * @param tenantId the tenant ID
     * @param sdkClient the SDK client (may be null)
     * @param client the OpenSearch client
     * @param xContentRegistry the content registry for parsing
     * @param listener receives String[]{url, name} — never called with onFailure
     */
    public static void getModelMetadata(
        String modelId,
        String tenantId,
        SdkClient sdkClient,
        Client client,
        NamedXContentRegistry xContentRegistry,
        ActionListener<String[]> listener
    ) {
        // Primarily for test compatibility — sdkClient may be null in unit tests.
        // TODO: Update tests to mock this
        if (sdkClient == null) {
            listener.onResponse(new String[] { modelId, modelId });
            return;
        }

        getModel(modelId, tenantId, sdkClient, client, xContentRegistry, ActionListener.wrap(mlModel -> {
            String modelName = mlModel.getName();
            resolveModelUrl(
                mlModel,
                tenantId,
                sdkClient,
                client,
                ActionListener.wrap(url -> { listener.onResponse(new String[] { url, modelName }); }, e -> {
                    log.debug("Failed to resolve model URL, using model ID as fallback", e);
                    listener.onResponse(new String[] { modelId, modelName });
                })
            );
        }, e -> {
            log.debug("Failed to fetch model for URL resolution, using model ID as fallback", e);
            listener.onResponse(new String[] { modelId, modelId });
        }));
    }

    /**
     * Adds a token usage tensor to the response and logs per-model usage.
     * Shared utility used by both MLChatAgentRunner and MLPlanExecuteAndReflectAgentRunner.
     *
     * @param modelTensors the response tensor list to add to
     * @param tokenTracker the token tracker (may be null)
     * @param tenantId the tenant ID for logging (may be null)
     * @param includeTokenUsage whether to include the token usage tensor in the response;
     *                          sub-agents always include the tensor regardless of this flag
     *                          so the parent agent can merge their usage
     */
    public static void addTokenUsageTensor(
        List<ModelTensors> modelTensors,
        AgentTokenTracker tokenTracker,
        String tenantId,
        boolean includeTokenUsage
    ) {
        if (tokenTracker == null || !tokenTracker.hasUsage()) {
            return;
        }

        Map<String, Object> tokenUsageMap = tokenTracker.toOutputMap();

        // Sub-agents always include the tensor so the parent can merge their usage
        if (includeTokenUsage || tokenTracker.isSubAgent()) {
            modelTensors
                .add(
                    ModelTensors
                        .builder()
                        .mlModelTensors(List.of(ModelTensor.builder().name(AgentTokenTracker.TOKEN_USAGE).dataAsMap(tokenUsageMap).build()))
                        .build()
                );
        }

        logTokenUsageDetails(tokenTracker, tokenUsageMap, tenantId);
    }

    /**
     * Logs structured per-model token usage for analytics/monitoring.
     * Skips logging for sub-agents since the parent agent logs the merged totals.
     *
     * @param tokenTracker the token tracker
     * @param tokenUsageMap the pre-computed output map from the tracker
     * @param tenantId the tenant ID for logging (may be null)
     */
    @SuppressWarnings("unchecked")
    public static void logTokenUsageDetails(AgentTokenTracker tokenTracker, Map<String, Object> tokenUsageMap, String tenantId) {
        if (tokenTracker == null || tokenUsageMap == null) {
            return;
        }

        // Skip logging for sub-agents — the parent agent logs the merged totals
        if (tokenTracker.isSubAgent()) {
            return;
        }

        Object perModelObj = tokenUsageMap.get(AgentTokenTracker.PER_MODEL_USAGE);
        if (perModelObj instanceof List) {
            List<Map<String, Object>> perModelUsage = (List<Map<String, Object>>) perModelObj;
            long eventTime = System.currentTimeMillis();
            for (Map<String, Object> modelUsage : perModelUsage) {
                Map<String, Object> logEntry = new java.util.LinkedHashMap<>();
                logEntry.put("tenantId", tenantId);
                logEntry.put("model_usage", modelUsage);
                logEntry.put("eventTime", eventTime);
                log.info("{}", StringUtils.toJson(logEntry));
            }
        }
    }

    // ---- Structured metric logging methods for CloudWatch metric filter extraction ----

    private static void logMetric(boolean isError, String metricType, Object... kvPairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("metric_type", metricType);
        if (kvPairs.length % 2 != 0) {
            log.warn("logMetric called with odd number of kvPairs for metric_type={}, dropping last unpaired key", metricType);
        }
        for (int i = 0; i + 1 < kvPairs.length; i += 2) {
            m.put(String.valueOf(kvPairs[i]), kvPairs[i + 1]);
        }
        if (isError) {
            log.error(toJson(m));
        } else {
            log.info(toJson(m));
        }
    }

    /**
     * Logs a structured metric for an agent execution failure. Emitted at ERROR level.
     *
     * @param agentType  the agent type (e.g. CONVERSATIONAL, PLAN_EXECUTE_AND_REFLECT), or "unknown" if unavailable
     * @param agentId    the executing agent's ID
     * @param tenantId   the tenant ID
     * @param latencyMs  elapsed time in milliseconds before the failure occurred (0 if not measured)
     * @param statusCode the HTTP status code string describing the failure reason
     */
    public static void logAgentExecutionFailure(String agentType, String agentId, String tenantId, long latencyMs, String statusCode) {
        logMetric(
            true,
            "AgentExecutionFailure",
            "agentType",
            agentType,
            "agentId",
            agentId,
            "tenantId",
            tenantId,
            "latencyMs",
            latencyMs,
            "statusCode",
            statusCode
        );
    }

    /**
     * Logs a structured metric for agent execution latency on success. Emitted at INFO level.
     *
     * @param agentType the agent type
     * @param agentId   the executing agent's ID
     * @param tenantId  the tenant ID
     * @param latencyMs elapsed time in milliseconds for the execution
     */
    public static void logAgentExecutionLatency(String agentType, String agentId, String tenantId, long latencyMs) {
        logMetric(false, "AgentExecutionLatency", "agentType", agentType, "agentId", agentId, "tenantId", tenantId, "latencyMs", latencyMs);
    }

    /**
     * Logs a structured metric for agent execution latency on success, including the async task ID. Emitted at INFO level.
     *
     * @param agentType the agent type
     * @param agentId   the executing agent's ID
     * @param tenantId  the tenant ID
     * @param latencyMs elapsed time in milliseconds for the execution
     * @param taskId    the async ML task ID
     */
    public static void logAgentExecutionLatency(String agentType, String agentId, String tenantId, long latencyMs, String taskId) {
        logMetric(
            false,
            "AgentExecutionLatency",
            "agentType",
            agentType,
            "agentId",
            agentId,
            "tenantId",
            tenantId,
            "latencyMs",
            latencyMs,
            "taskId",
            taskId
        );
    }

    /**
     * Logs a structured metric for a successful tool invocation. Emitted at INFO level.
     *
     * @param toolName the name of the tool that was invoked
     * @param agentId  the executing agent's ID
     * @param tenantId the tenant ID
     */
    public static void logToolInvocation(String toolName, String agentId, String tenantId) {
        logMetric(false, "ToolInvocation", "toolName", toolName, "agentId", agentId, "tenantId", tenantId);
    }

    /**
     * Logs a structured metric for a tool execution failure. Emitted at ERROR level.
     *
     * @param toolName   the name of the tool that failed
     * @param agentId    the executing agent's ID
     * @param tenantId   the tenant ID
     * @param statusCode the HTTP status code string describing the failure
     */
    public static void logToolFailure(String toolName, String agentId, String tenantId, String statusCode) {
        logMetric(true, "ToolFailure", "toolName", toolName, "agentId", agentId, "tenantId", tenantId, "statusCode", statusCode);
    }

    /**
     * Logs a structured metric for an LLM model invocation failure. Emitted at ERROR level.
     *
     * @param modelId    the model ID that failed
     * @param agentId    the executing agent's ID
     * @param tenantId   the tenant ID
     * @param statusCode the HTTP status code string describing the failure
     */
    public static void logModelInvocationFailure(String modelId, String agentId, String tenantId, String statusCode) {
        logMetric(true, "ModelInvocationFailure", "modelId", modelId, "agentId", agentId, "tenantId", tenantId, "statusCode", statusCode);
    }

    /**
     * Logs a structured metric for time-to-first-token from a streaming model response. Emitted at INFO level.
     *
     * @param modelId           the model ID
     * @param tenantId          the tenant ID
     * @param timeToFirstTokenMs elapsed time in milliseconds until the first token was received
     */
    public static void logTimeToFirstToken(String modelId, String tenantId, long timeToFirstTokenMs) {
        logMetric(false, "TimeToFirstToken", "modelId", modelId, "tenantId", tenantId, "timeToFirstTokenMs", timeToFirstTokenMs);
    }

    /** Tools loaded from an agent's MCP connectors, plus the connectors that failed and why. */
    @Getter
    @AllArgsConstructor
    public static class McpToolLoadResult {
        private final List<MLToolSpec> toolSpecs;
        /** Number of mcp_connectors entries. */
        private final int configuredConnectorsCount;
        /**
         * Number of mcp_connectors entries that failed. Kept besides failedConnectors because that map is keyed
         * by connector id, so a repeated or missing id is one key; allConnectorsFailed compares per entry.
         */
        private final int failedConnectorsCount;
        private final Map<String, McpConnectorFailure> failedConnectors;

        /** True when MCP connectors are configured and every one of them failed. */
        public boolean allConnectorsFailed() {
            return configuredConnectorsCount > 0 && failedConnectorsCount >= configuredConnectorsCount;
        }
    }

    /** Why an MCP connector failed: the root cause's type and message, and the HTTP status of the failure. */
    @Getter
    @AllArgsConstructor
    public static class McpConnectorFailure {
        /**
         * Exceptions from this package name the actual network problem (unknown host, refused connection, timeout).
         * They are preferred over the innermost cause, which for a refused connection is often a bare
         * ClosedChannelException that says nothing about what went wrong.
         */
        private static final String NETWORK_EXCEPTION_PACKAGE = "java.net.";

        private final String type;
        /** The root cause's message, or null if it has none. */
        private final String message;
        private final RestStatus status;

        static McpConnectorFailure of(Throwable t) {
            if (t == null) {
                return new McpConnectorFailure("unknown error", null, RestStatus.INTERNAL_SERVER_ERROR);
            }
            Throwable cause = rootCause(t);
            String message = cause.getMessage();
            return new McpConnectorFailure(
                exceptionType(cause),
                message == null || message.isBlank() ? null : message,
                ExceptionsHelper.status(ExceptionsHelper.unwrapCause(t))
            );
        }

        /** True for a 4xx failure, such as a deleted connector, a connector that isn't an MCP connector or a bad tool filter. */
        public boolean isClientError() {
            return status.getStatus() >= 400 && status.getStatus() < 500;
        }

        /**
         * True when ml-commons raised the failure itself because the connector is missing or isn't an MCP connector.
         * Those messages name only the connector id, so they can be returned, unlike causes from the remote MCP call.
         */
        public boolean isMessageReturnable() {
            return OpenSearchStatusException.class.getSimpleName().equals(type)
                && message != null
                && (message.startsWith(CONNECTOR_NOT_FOUND_MESSAGE) || message.endsWith(NOT_AN_MCP_CONNECTOR_MESSAGE));
        }

        /** "ExceptionType: message", or the type alone when there is no message. */
        @Override
        public String toString() {
            return message == null ? type : type + ": " + message;
        }

        /**
         * The first network exception (see {@link #NETWORK_EXCEPTION_PACKAGE}) in the cause chain, else the innermost
         * cause. The walk stops at a cause already seen, since a chain can loop through more than one exception.
         */
        private static Throwable rootCause(Throwable t) {
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Throwable cause = t;
            while (true) {
                if (cause.getClass().getName().startsWith(NETWORK_EXCEPTION_PACKAGE)) {
                    return cause;
                }
                seen.add(cause);
                Throwable next = cause.getCause();
                if (next == null || seen.contains(next)) {
                    return cause;
                }
                cause = next;
            }
        }

        /** The simple class name, or the full name for an anonymous class, whose simple name is empty. */
        private static String exceptionType(Throwable t) {
            String simpleName = t.getClass().getSimpleName();
            return simpleName.isEmpty() ? t.getClass().getName() : simpleName;
        }
    }
}
