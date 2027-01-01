/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.mcpserver;

import static org.opensearch.common.xcontent.json.JsonXContent.jsonXContent;
import static org.opensearch.core.xcontent.XContentParserUtils.ensureExpectedToken;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.opensearch.OpenSearchException;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.common.collect.Tuple;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.LoggingDeprecationHandler;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.query.IdsQueryBuilder;
import org.opensearch.index.query.MatchAllQueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.MLIndex;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.common.transport.mcpserver.requests.McpToolBaseInput;
import org.opensearch.ml.common.transport.mcpserver.requests.register.McpToolRegisterInput;
import org.opensearch.ml.common.utils.StringUtils;
import org.opensearch.ml.common.utils.ToolUtils;
import org.opensearch.ml.rest.mcpserver.ToolFactoryWrapper;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableMap;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.log4j.Log4j2;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Helper for creating stateless MCP tool specifications.
 */
@Log4j2
public class McpToolsHelper {
    public static final int MAX_TOOL_NUMBER = 1000;
    static final String OBJECT_TYPE = "object";
    static final String DEFAULT_INPUT_SCHEMA = "{\"type\":\"object\"}";
    private static final JacksonMcpJsonMapper JSON_MAPPER = new JacksonMcpJsonMapper(JsonMapper.shared());
    private final Client client;
    private final ToolFactoryWrapper toolFactoryWrapper;

    public McpToolsHelper(Client client, ToolFactoryWrapper toolFactoryWrapper) {
        this.client = client;
        this.toolFactoryWrapper = toolFactoryWrapper;
    }

    /**
     * Create stateless MCP tool specification from existing tool definition.
     */
    public McpStatelessServerFeatures.AsyncToolSpecification createToolSpecification(McpToolBaseInput tool) {
        String toolName = Optional.ofNullable(tool.getName()).orElse(tool.getType());
        Tool.Factory factory = toolFactoryWrapper.getToolsFactories().get(tool.getType());
        if (factory == null) {
            throw new RuntimeException("Failed to find tool factory for tool type: " + tool.getType());
        }

        Tool actualTool = factory.create(Optional.ofNullable(tool.getParameters()).orElse(ImmutableMap.of()));

        // Schema precedence: registered attributes, then the tool instance, then the tool type's defaults.
        String schema = Optional.ofNullable(getSchema(tool.getAttributes())).orElse(getSchema(actualTool.getAttributes()));
        McpSchema.JsonSchema inputSchema = schema != null ? toObjectSchema(schema) : defaultSchema(toolName, factory);

        String description = Optional.ofNullable(tool.getDescription()).orElse(factory.getDefaultDescription());

        return new McpStatelessServerFeatures.AsyncToolSpecification(
            McpSchema.Tool.builder().name(toolName).description(String.valueOf(description)).inputSchema(inputSchema).build(),
            (ctx, request) -> Mono.create(sink -> {
                // Tools may respond with non-String outputs (e.g. SearchIndexTool returns ModelTensorOutput when
                // return_raw_response is true), so serialize the output instead of assuming it is a String.
                ActionListener<Object> actionListener = ActionListener
                    .wrap(
                        r -> sink
                            .success(
                                new McpSchema.CallToolResult(
                                    List.of(new McpSchema.TextContent(ToolUtils.parseResponse(r))),
                                    false,
                                    null,
                                    Map.of()
                                )
                            ),
                        e -> {
                            log.error("Failed to execute tool, tool name: {}", toolName, e);
                            sink.success(toolErrorResult(e));
                        }
                    );

                try {
                    actualTool.run(StringUtils.getParameterMap(request.arguments()), actionListener);
                } catch (Exception e) {
                    actionListener.onFailure(e);
                }
            })
        );
    }

    /**
     * Parses the tool's input schema. MCP requires an object schema, and MCP SDK clients (for example the Python SDK
     * 2.x and the TypeScript SDK) reject the whole tools/list response when "type" is missing or is not "object". A
     * schema without a type is treated as an object; a schema with another type is rejected.
     */
    static McpSchema.JsonSchema toObjectSchema(String schema) {
        McpSchema.JsonSchema parsed;
        try {
            parsed = JSON_MAPPER.readValue(schema, McpSchema.JsonSchema.class);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid tool input schema: " + e.getMessage(), e);
        }
        if (parsed == null) {
            return toObjectSchema(DEFAULT_INPUT_SCHEMA);
        }
        requireSubschemas("properties", parsed.properties());
        requireSubschemas("$defs", parsed.defs());
        requireSubschemas("definitions", parsed.definitions());
        if (parsed.required() != null && parsed.required().contains(null)) {
            throw new IllegalArgumentException("Invalid tool input schema: \"required\" must list property names, got null");
        }
        parsed = withObjectProperties(parsed);
        if (parsed.type() != null) {
            if (!OBJECT_TYPE.equals(parsed.type())) {
                throw new IllegalArgumentException("Tool input schema must have type \"object\", got \"" + parsed.type() + "\"");
            }
            return parsed;
        }
        return new McpSchema.JsonSchema(
            OBJECT_TYPE,
            parsed.properties(),
            parsed.required(),
            parsed.additionalProperties(),
            parsed.defs(),
            parsed.definitions()
        );
    }

    /**
     * Each value under properties, $defs or definitions must itself be a schema: an object, or true/false. A value like
     * "q": "string" is not, and SDK clients reject the whole tools/list response because of it.
     */
    private static void requireSubschemas(String keyword, Map<String, Object> subschemas) {
        if (subschemas == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : subschemas.entrySet()) {
            Object value = entry.getValue();
            if (!(value instanceof Map) && !(value instanceof Boolean)) {
                throw new IllegalArgumentException(
                    "Invalid tool input schema: \""
                        + keyword
                        + "."
                        + entry.getKey()
                        + "\" must be a schema object, got "
                        + describeJson(value)
                );
            }
        }
    }

    /**
     * JSON Schema allows true and false as property schemas, but some SDK clients (for example the TypeScript SDK)
     * require every property to be an object. Advertise true as {} and false as {"not":{}}, which mean the same.
     */
    private static McpSchema.JsonSchema withObjectProperties(McpSchema.JsonSchema schema) {
        Map<String, Object> properties = schema.properties();
        if (properties == null || properties.values().stream().noneMatch(Boolean.class::isInstance)) {
            return schema;
        }
        Map<String, Object> converted = new java.util.LinkedHashMap<>();
        properties
            .forEach((name, value) -> converted.put(name, value instanceof Boolean b ? (b ? Map.of() : Map.of("not", Map.of())) : value));
        return new McpSchema.JsonSchema(
            schema.type(),
            converted,
            schema.required(),
            schema.additionalProperties(),
            schema.defs(),
            schema.definitions()
        );
    }

    private static String describeJson(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String) {
            return "a string";
        }
        if (value instanceof Number) {
            return "a number";
        }
        if (value instanceof List) {
            return "an array";
        }
        return value.getClass().getSimpleName();
    }

    /**
     * Schema for a tool registered without one: the tool type's default attributes, else an empty object schema.
     * Built-in and plugin factory defaults were not parsed before, so an unusable default is logged and replaced
     * instead of dropping the tool from tools/list.
     */
    private static McpSchema.JsonSchema defaultSchema(String toolName, Tool.Factory<?> factory) {
        try {
            String factorySchema = getSchema(factory.getDefaultAttributes());
            if (factorySchema != null) {
                return toObjectSchema(factorySchema);
            }
        } catch (RuntimeException e) {
            log.warn("Ignoring unusable default input schema of tool {}: {}", toolName, e.getMessage());
        }
        return toObjectSchema(DEFAULT_INPUT_SCHEMA);
    }

    /**
     * Reports a tool execution failure as a tool result with isError set, as the MCP spec asks, so the calling model
     * sees the error. JSON-RPC errors are left for protocol problems such as an unknown tool.
     */
    static McpSchema.CallToolResult toolErrorResult(Exception e) {
        String message = Optional.ofNullable(e.getMessage()).filter(m -> !m.isBlank()).orElse(e.getClass().getSimpleName());
        return new McpSchema.CallToolResult(List.of(new McpSchema.TextContent(message)), true, null, Map.of());
    }

    private static String getSchema(Map<String, Object> attrs) {
        if (attrs == null || attrs.isEmpty())
            return null;

        Object inputSchema = attrs.get(CommonValue.TOOL_INPUT_SCHEMA_FIELD);
        if (inputSchema == null)
            return null;

        // Pass through JSON strings as-is (avoid double-encoding)
        if (inputSchema instanceof String inputSchemaString) {
            inputSchemaString = inputSchemaString.trim();
            if (inputSchemaString.isEmpty())
                return null;
            return inputSchemaString;
        }

        // If it’s a JSON tree, serialize it
        if (inputSchema instanceof com.google.gson.JsonElement jsonElement) {
            return StringUtils.gson.toJson(jsonElement);
        }

        // If it’s a Map/POJO, serialize to JSON
        return StringUtils.gson.toJson(inputSchema);
    }

    /**
     * Search all tools from the MCP tools index
     */
    public void searchAllTools(ActionListener<List<McpToolRegisterInput>> listener) {
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<List<McpToolRegisterInput>> restoreListener = ActionListener.runBefore(listener, context::restore);
            ActionListener<SearchResponse> actionListener = ActionListener.wrap(r -> {
                List<McpToolRegisterInput> mcpTools = new ArrayList<>();
                List<IOException> errors = new ArrayList<>();

                Arrays.stream(Objects.requireNonNull(r.getHits().getHits())).forEach(x -> {
                    try {
                        McpToolRegisterInput mcpTool = parseMcpTool(x.getSourceAsString());
                        mcpTools.add(mcpTool);
                    } catch (IOException e) {
                        errors.add(e); // Collect the error instead of calling listener.onFailure
                    }
                });

                if (!errors.isEmpty()) {
                    // Create a composite exception with all errors
                    String errorMessage = String
                        .format("Failed to parse %d out of %d MCP tools", errors.size(), r.getHits().getHits().length);
                    OpenSearchException compositeException = new OpenSearchException(errorMessage);

                    // Add all errors as suppressed exceptions
                    for (IOException error : errors) {
                        compositeException.addSuppressed(error);
                    }

                    log.error("Multiple parsing errors occurred: {}", errorMessage);
                    restoreListener.onFailure(compositeException);
                } else {
                    restoreListener.onResponse(mcpTools);
                }
            }, e -> {
                if (e instanceof IndexNotFoundException) {
                    restoreListener.onResponse(new ArrayList<>());
                    return;
                }
                String errMsg = String.format(Locale.ROOT, "Failed to search mcp tools index with error: %s", e.getMessage());
                log.error(errMsg, e);
                restoreListener.onFailure(new OpenSearchException(errMsg));
            });

            client.search(buildSearchRequest(), actionListener);
        } catch (Exception e) {
            log.error("Failed to search mcp tools index", e);
            listener.onFailure(e);
        }
    }

    public void searchToolsWithVersion(List<String> toolNames, ActionListener<List<McpToolRegisterInput>> listener) {
        ActionListener<SearchResponse> actionListener = createSearchResponseListener(listener);
        SearchRequest searchRequest = buildSearchRequest(toolNames);
        searchRequest.source().version(true);
        client.search(searchRequest, actionListener);
    }

    private ActionListener<SearchResponse> createSearchResponseListener(ActionListener<List<McpToolRegisterInput>> listener) {
        return ActionListener.wrap(r -> {
            List<McpToolRegisterInput> mcpTools = new ArrayList<>();
            List<IOException> errors = new ArrayList<>();

            Arrays.stream(Objects.requireNonNull(r.getHits().getHits())).forEach(x -> {
                try {
                    McpToolRegisterInput mcpTool = parseMcpTool(x.getSourceAsString());
                    mcpTools.add(mcpTool);
                } catch (IOException e) {
                    errors.add(e);
                }
            });

            if (!errors.isEmpty()) {
                // Create a composite exception with all errors
                String errorMessage = String.format("Failed to parse %d out of %d MCP tools", errors.size(), r.getHits().getHits().length);
                OpenSearchException compositeException = new OpenSearchException(errorMessage);

                // Add all errors as suppressed exceptions
                for (IOException error : errors) {
                    compositeException.addSuppressed(error);
                }

                log.error("Multiple parsing errors occurred: {}", errorMessage);
                listener.onFailure(compositeException);
            } else {
                listener.onResponse(mcpTools);
            }
        }, e -> {
            String errMsg = String.format(Locale.ROOT, "Failed to search mcp tools index with error: %s", e.getMessage());
            log.error(errMsg, e);
            listener.onFailure(new OpenSearchException(errMsg));
        });
    }

    public void searchToolsWithPrimaryTermAndSeqNo(List<String> toolNames, ActionListener<SearchResponse> listener) {
        SearchRequest searchRequest = buildSearchRequest(toolNames);
        searchRequest.source().seqNoAndPrimaryTerm(true);
        searchRequest.source().size(MAX_TOOL_NUMBER);
        client.search(searchRequest, listener);
    }

    public void searchAllToolsWithVersion(ActionListener<Map<String, Tuple<McpToolRegisterInput, Long>>> listener) {
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<Map<String, Tuple<McpToolRegisterInput, Long>>> restoreListener = ActionListener
                .runBefore(listener, context::restore);
            ActionListener<SearchResponse> actionListener = ActionListener.wrap(r -> {
                Map<String, Tuple<McpToolRegisterInput, Long>> mcpTools = new HashMap<>();
                List<IOException> errors = new ArrayList<>();

                Arrays.stream(Objects.requireNonNull(r.getHits().getHits())).forEach(x -> {
                    long version = x.getVersion();
                    try {
                        McpToolRegisterInput mcpTool = parseMcpTool(x.getSourceAsString());
                        mcpTools.put(mcpTool.getName(), Tuple.tuple(mcpTool, version));
                    } catch (IOException e) {
                        errors.add(e); // Collect the error instead of calling restoreListener.onFailure
                    }
                });

                if (!errors.isEmpty()) {
                    // Create a composite exception with all errors
                    String errorMessage = String
                        .format("Failed to parse %d out of %d MCP tools", errors.size(), r.getHits().getHits().length);
                    OpenSearchException compositeException = new OpenSearchException(errorMessage);

                    // Add all errors as suppressed exceptions
                    for (IOException error : errors) {
                        compositeException.addSuppressed(error);
                    }

                    log.error("Multiple parsing errors occurred: {}", errorMessage);
                    restoreListener.onFailure(compositeException);
                } else {
                    restoreListener.onResponse(mcpTools);
                }
            }, e -> {
                String errMsg = String.format(Locale.ROOT, "Failed to search mcp tools index with error: %s", e.getMessage());
                log.error(errMsg, e);
                restoreListener.onFailure(new OpenSearchException(errMsg));
            });
            client.search(buildSearchRequest(), actionListener);
        } catch (Exception e) {
            log.error("Failed to search mcp tools index", e);
            listener.onFailure(e);
        }
    }

    private SearchRequest buildSearchRequest() {
        SearchRequest searchRequest = new SearchRequest();
        searchRequest.indices(MLIndex.MCP_TOOLS.getIndexName());

        MatchAllQueryBuilder queryBuilder = QueryBuilders.matchAllQuery();
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        searchSourceBuilder.version(true);
        searchSourceBuilder.query(queryBuilder);
        searchRequest.source(searchSourceBuilder);
        searchRequest.source().size(MAX_TOOL_NUMBER);
        return searchRequest;
    }

    private SearchRequest buildSearchRequest(List<String> toolNames) {
        SearchRequest searchRequest = new SearchRequest();
        searchRequest.indices(MLIndex.MCP_TOOLS.getIndexName());

        // Tool documents are always indexed, updated and deleted with the tool name as the document id, so look the
        // tools up by document id. An analysed match query on the `name` text field splits on '-' and lowercases, so it
        // returned every tool sharing a single token, which made `_remove` delete unrelated tools. (Note '_' does not
        // split: it is Word_Break=ExtendNumLet in UAX #29, so `a_b` stays one token. Only '-' breaks.)
        //
        // Callers must pass a non-empty list: an ids query with no ids matches nothing, whereas the bool/should query
        // this replaced matched everything when it had no clauses. Every caller reaches here via a request whose
        // validate() rejects an empty tool list, so this is a precondition rather than a case to handle.
        IdsQueryBuilder queryBuilder = QueryBuilders.idsQuery().addIds(toolNames.toArray(new String[0]));
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        searchSourceBuilder.query(queryBuilder);
        searchRequest.source(searchSourceBuilder);
        searchRequest.source().size(MAX_TOOL_NUMBER);
        return searchRequest;
    }

    private McpToolRegisterInput parseMcpTool(String input) throws IOException {
        try (XContentParser parser = jsonXContent.createParser(NamedXContentRegistry.EMPTY, LoggingDeprecationHandler.INSTANCE, input)) {
            ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
            return McpToolRegisterInput.parse(parser);
        } catch (IOException e) {
            log.error("Failed to parse mcp tools configuration: {}", input);
            throw e;
        }
    }
}
