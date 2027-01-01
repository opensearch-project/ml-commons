/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.LoggingDeprecationHandler;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.dataset.TextDocsInputDataSet;
import org.opensearch.ml.common.input.MLInput;
import org.opensearch.ml.common.memorycontainer.MemoryStrategy;
import org.opensearch.ml.common.output.model.ModelResultFilter;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;
import org.opensearch.ml.common.transport.deploy.MLDeployModelRequest;
import org.opensearch.ml.common.transport.memorycontainer.MLCreateMemoryContainerInput;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLUpdateMemoryContainerInput;
import org.opensearch.ml.common.transport.model_group.MLRegisterModelGroupInput;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupInput;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelInput;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelsRequest;
import org.opensearch.ml.common.transport.upload_chunk.MLRegisterModelMetaInput;
import org.opensearch.search.SearchModule;

/**
 * An object, a nested array or null inside a string array of a request body is a 400, not a 500.
 */
public class StringArrayElementParseTest {

    private static final String[] BAD_ELEMENTS = { "{}", "[\"a\"]", "null" };

    @Test
    public void arrayElementText_RejectsNonScalars() throws IOException {
        for (String element : BAD_ELEMENTS) {
            XContentParser parser = parser("[" + element + "]");
            parser.nextToken();
            IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class,
                () -> StringUtils.arrayElementText(parser, "backend_roles")
            );
            assertTrue(e.getMessage(), e.getMessage().startsWith("[backend_roles] must contain only string values, found "));
        }
    }

    @Test
    public void arrayElementText_SkipsRejectedContainer() throws IOException {
        XContentParser parser = parser("[{\"a\": [1]}, \"b\"]");
        assertThrows(IllegalArgumentException.class, () -> nextText(parser));
        assertEquals(XContentParser.Token.END_OBJECT, parser.currentToken());
        assertEquals("b", nextText(parser));
    }

    @Test
    public void arrayElementText_ReadsScalarsAsText() throws IOException {
        XContentParser parser = parser("[\"a\", 1, true]");
        assertEquals("a", nextText(parser));
        assertEquals("1", nextText(parser));
        assertEquals("true", nextText(parser));
    }

    @Test
    public void deployAndUndeploy_RejectNonStringIds() {
        assertRejected("node_ids", json -> MLDeployModelRequest.parse(json, "model", null), "{\"node_ids\": [%s]}");
        assertRejected("node_ids", MLUndeployModelInput::parse, "{\"node_ids\": [%s]}");
        assertRejected("model_ids", MLUndeployModelInput::parse, "{\"model_ids\": [%s]}");
        assertRejected("node_ids", json -> MLUndeployModelsRequest.parse(json, null), "{\"node_ids\": [%s]}");
        assertRejected("model_ids", json -> MLUndeployModelsRequest.parse(json, null), "{\"model_ids\": [%s]}");
    }

    @Test
    public void backendRoles_RejectNonStringRoles() {
        String body = "{\"name\": \"n\", \"backend_roles\": [%s]}";
        assertRejected("backend_roles", MLRegisterModelGroupInput::parse, body);
        assertRejected("backend_roles", MLUpdateModelGroupInput::parse, body);
        assertRejected("backend_roles", MLCreateMemoryContainerInput::parse, body);
        assertRejected("backend_roles", MLUpdateMemoryContainerInput::parse, body);
        assertRejected(
            "backend_roles",
            json -> MLRegisterModelInput.parse(json, false),
            "{\"function_name\": \"remote\", \"backend_roles\": [%s]}"
        );
        assertRejected("backend_roles", MLRegisterModelMetaInput::parse, body);
        assertRejected("backend_roles", MLCreateConnectorInput::parse, body);
        assertRejected("backend_roles", json -> new HttpConnector("http", json), body);
    }

    @Test
    public void otherStringArrays_RejectNonStringValues() {
        assertRejected(
            "model_node_ids",
            json -> MLRegisterModelInput.parse(json, false),
            "{\"function_name\": \"remote\", \"model_node_ids\": [%s]}"
        );
        assertRejected("namespace", MemoryStrategy::parse, "{\"type\": \"SEMANTIC\", \"namespace\": [%s]}");
        assertRejected("target_response", ModelResultFilter::parse, "{\"target_response\": [%s]}");
        assertRejected("target_response", json -> MLInput.parse(json, "kmeans"), "{\"target_response\": [%s]}");
        assertRejected("text_docs", json -> MLInput.parse(json, "kmeans"), "{\"text_docs\": [%s]}");
        assertRejected("input_index", json -> MLInput.parse(json, "kmeans"), "{\"input_index\": [%s]}");
    }

    @Test
    public void textDocs_RejectsObjectsButKeepsNullDocs() throws IOException {
        assertRejected("text_docs", json -> MLInput.parse(json, "text_embedding"), "{\"text_docs\": [%s]}", "{}", "[\"a\"]");
        MLInput input = MLInput.parse(objectParser("{\"text_docs\": [\"a\", null]}"), "text_embedding");
        assertEquals(Arrays.asList("a", null), ((TextDocsInputDataSet) input.getInputDataset()).getDocs());
    }

    private interface Parse {
        Object apply(XContentParser parser) throws IOException;
    }

    private static void assertRejected(String field, Parse parse, String template) {
        assertRejected(field, parse, template, BAD_ELEMENTS);
    }

    private static void assertRejected(String field, Parse parse, String template, String... elements) {
        for (String element : elements) {
            String json = String.format(java.util.Locale.ROOT, template, element);
            ThrowingRunnable run = () -> parse.apply(objectParser(json));
            IllegalArgumentException e = assertThrows(json, IllegalArgumentException.class, run);
            assertTrue(json + " -> " + e.getMessage(), e.getMessage().startsWith("[" + field + "] must contain only string values"));
        }
    }

    private static String nextText(XContentParser parser) throws IOException {
        parser.nextToken();
        return StringUtils.arrayElementText(parser, "field");
    }

    private static XContentParser objectParser(String json) throws IOException {
        XContentParser parser = parser(json);
        parser.nextToken();
        return parser;
    }

    private static XContentParser parser(String json) throws IOException {
        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(
                new NamedXContentRegistry(new SearchModule(Settings.EMPTY, Collections.emptyList()).getNamedXContents()),
                LoggingDeprecationHandler.INSTANCE,
                json
            );
        if (json.startsWith("[")) {
            parser.nextToken();
        }
        return parser;
    }
}
