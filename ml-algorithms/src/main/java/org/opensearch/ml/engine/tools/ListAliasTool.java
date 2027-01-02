/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.tools;

import static org.opensearch.ml.common.CommonValue.TOOL_INPUT_SCHEMA_FIELD;
import static org.opensearch.ml.common.utils.StringUtils.gson;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.apache.commons.lang3.StringUtils;
import org.opensearch.action.admin.indices.alias.get.GetAliasesRequest;
import org.opensearch.action.admin.indices.alias.get.GetAliasesResponse;
import org.opensearch.cluster.metadata.AliasMetadata;
import org.opensearch.core.action.ActionListener;
import org.opensearch.ml.common.spi.tools.Parser;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.common.spi.tools.ToolAnnotation;
import org.opensearch.ml.common.utils.ToolUtils;
import org.opensearch.ml.engine.tools.parser.ToolParser;
import org.opensearch.transport.client.Client;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;

@Log4j2
@ToolAnnotation(ListAliasTool.TYPE)
public class ListAliasTool implements Tool {
    public static final String TYPE = "ListAliasTool";
    public static final String STRICT_FIELD = "strict";
    public static final String DEFAULT_DESCRIPTION = String
        .join(
            " ",
            "This tool returns a deduplicated list of index aliases in the OpenSearch cluster that the current user can access.",
            "Use it to discover alias names instead of listing every underlying index, and search an alias to cover all of its indices.",
            "Optional argument: `aliases`, a list of alias names or wildcard patterns such as `logs-*` (default is an empty list meaning all aliases)."
        );
    public static final String DEFAULT_INPUT_SCHEMA = "{\"type\":\"object\","
        + "\"properties\":{\"aliases\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},"
        + "\"description\":\"OpenSearch alias names or wildcard patterns. "
        + "for example: [\\\"alias1\\\", \\\"logs-*\\\"], use empty array [] to list all aliases in the cluster\"}},"
        + "\"additionalProperties\":false}";
    public static final Map<String, Object> DEFAULT_ATTRIBUTES = Map.of(TOOL_INPUT_SCHEMA_FIELD, DEFAULT_INPUT_SCHEMA, STRICT_FIELD, false);

    @Setter
    @Getter
    private String name = ListAliasTool.TYPE;
    @Getter
    @Setter
    private String description = DEFAULT_DESCRIPTION;
    @Getter
    @Setter
    private Map<String, Object> attributes;
    @Getter
    private String version;

    private Client client;
    @Setter
    private Parser<?, ?> inputParser;
    @Setter
    private Parser outputParser;

    public ListAliasTool(Client client) {
        this.client = client;

        this.attributes = new HashMap<>();
        attributes.put(TOOL_INPUT_SCHEMA_FIELD, DEFAULT_INPUT_SCHEMA);
        attributes.put(STRICT_FIELD, false);
    }

    @Override
    public <T> void run(Map<String, String> originalParameters, ActionListener<T> listener) {
        try {
            Map<String, String> parameters = ToolUtils.extractInputParameters(originalParameters, attributes);
            final String[] aliases = parseAliases(parameters.get("aliases"));

            // An empty alias array makes the request match all aliases the caller can access.
            final GetAliasesRequest request = new GetAliasesRequest(aliases);

            client.admin().indices().getAliases(request, ActionListener.wrap(response -> {
                try {
                    String output = gson.toJson(extractAliasNames(response));
                    @SuppressWarnings("unchecked")
                    T result = (T) (outputParser != null ? outputParser.parse(output) : output);
                    listener.onResponse(result);
                } catch (Exception e) {
                    listener.onFailure(e);
                }
            }, listener::onFailure));
        } catch (Exception e) {
            log.error("Failed to run ListAliasTool", e);
            listener.onFailure(e);
        }
    }

    private static String[] parseAliases(String aliasesParam) {
        if (StringUtils.isBlank(aliasesParam)) {
            return new String[0];
        }
        List<String> aliases = new ArrayList<>();
        try {
            JsonElement element = JsonParser.parseString(aliasesParam);
            if (!element.isJsonArray()) {
                throw new IllegalArgumentException("Parameter 'aliases' must be a JSON array of strings");
            }
            for (JsonElement item : element.getAsJsonArray()) {
                if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString() || StringUtils.isBlank(item.getAsString())) {
                    throw new IllegalArgumentException("Parameter 'aliases' must only contain non-empty strings");
                }
                aliases.add(item.getAsString());
            }
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("Parameter 'aliases' must be a valid JSON array of strings", e);
        }
        return aliases.toArray(new String[0]);
    }

    private static List<String> extractAliasNames(GetAliasesResponse response) {
        TreeSet<String> names = new TreeSet<>();
        for (List<AliasMetadata> indexAliases : response.getAliases().values()) {
            for (AliasMetadata aliasMetadata : indexAliases) {
                names.add(aliasMetadata.alias());
            }
        }
        return new ArrayList<>(names);
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public boolean validate(Map<String, String> parameters) {
        // All arguments are optional, so any non-null parameter map is valid.
        return parameters != null;
    }

    /**
     * Factory for the {@link ListAliasTool}
     */
    public static class Factory implements Tool.Factory<ListAliasTool> {
        private Client client;

        private static Factory INSTANCE;

        /**
         * Create or return the singleton factory instance
         */
        public static Factory getInstance() {
            if (INSTANCE != null) {
                return INSTANCE;
            }
            synchronized (ListAliasTool.class) {
                if (INSTANCE != null) {
                    return INSTANCE;
                }
                INSTANCE = new Factory();
                return INSTANCE;
            }
        }

        /**
         * Initialize this factory
         * @param client The OpenSearch client
         */
        public void init(Client client) {
            this.client = client;
        }

        @Override
        public ListAliasTool create(Map<String, Object> params) {
            ListAliasTool tool = new ListAliasTool(client);
            tool.setOutputParser(ToolParser.createFromToolParams(params));
            return tool;
        }

        @Override
        public String getDefaultDescription() {
            return DEFAULT_DESCRIPTION;
        }

        @Override
        public String getDefaultType() {
            return TYPE;
        }

        @Override
        public String getDefaultVersion() {
            return null;
        }

        @Override
        public Map<String, Object> getDefaultAttributes() {
            return DEFAULT_ATTRIBUTES;
        }
    }
}
