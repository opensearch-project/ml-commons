/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.memorycontainer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;

import org.junit.Test;
import org.opensearch.common.xcontent.LoggingDeprecationHandler;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.common.ParsingException;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.transport.memorycontainer.memory.MLAddMemoriesInput;
import org.opensearch.ml.common.transport.session.MLCreateSessionInput;

public class MemoryObjectFieldParseTest {

    private static final String MESSAGES = "\"messages\": [{\"role\": \"user\", \"content\": [{\"type\": \"text\", \"text\": \"hi\"}]}]";

    @Test
    public void addMemories_NonObjectField_IsRejected() {
        for (String field : new String[] { "namespace", "tags", "metadata", "parameters", "structured_data", "structured_data_blob" }) {
            for (String value : new String[] { "\"x\"", "[1]", "5" }) {
                assertRejected(field + "=" + value, () -> addMemories("{" + MESSAGES + ", \"" + field + "\": " + value + "}"));
            }
        }
    }

    @Test
    public void addMemories_NonObjectMessageContent_IsRejected() {
        assertRejected("content", () -> addMemories("{\"messages\": [{\"role\": \"user\", \"content\": [\"hi\"]}]}"));
    }

    @Test
    public void addMemories_ObjectFields_AreKept() throws IOException {
        MLAddMemoriesInput input = addMemories(
            "{" + MESSAGES + ", \"namespace\": {\"user_id\": \"u1\"}, \"tags\": {\"topic\": \"x\"}, \"structured_data\": {\"a\": 1}}"
        );
        assertEquals(Map.of("user_id", "u1"), input.getNamespace());
        assertEquals(Map.of("topic", "x"), input.getTags());
        assertEquals(Map.of("a", 1), input.getStructuredData());
        assertEquals("text", input.getMessages().get(0).getContent().get(0).get("type"));
    }

    @Test
    public void addMemories_NullFields_AreAccepted() throws IOException {
        MLAddMemoriesInput input = addMemories("{" + MESSAGES + ", \"namespace\": null, \"tags\": null, \"structured_data\": null}");
        assertEquals(1, input.getMessages().size());
    }

    @Test
    public void createSession_NonObjectField_IsRejected() {
        for (String field : new String[] { "namespace", "metadata", "agents", "additional_info" }) {
            for (String value : new String[] { "\"x\"", "[\"a\"]" }) {
                assertRejected(field + "=" + value, () -> MLCreateSessionInput.parse(parser("{\"" + field + "\": " + value + "}")));
            }
        }
    }

    @Test
    public void createSession_ObjectNamespace_IsKept() throws IOException {
        MLCreateSessionInput input = MLCreateSessionInput.parse(parser("{\"namespace\": {\"user_id\": \"u1\"}}"));
        assertEquals(Map.of("user_id", "u1"), input.getNamespace());
    }

    @Test
    public void memoryConfiguration_NonObjectParameters_IsRejected() {
        for (String value : new String[] { "\"x\"", "[1]" }) {
            assertRejected(value, () -> MemoryConfiguration.parse(parser("{\"parameters\": " + value + "}")));
        }
    }

    @Test
    public void memoryStrategy_NonObjectConfiguration_IsRejected() {
        for (String value : new String[] { "\"x\"", "[1]" }) {
            assertRejected(
                value,
                () -> MemoryStrategy
                    .parse(parser("{\"type\": \"SEMANTIC\", \"namespace\": [\"user_id\"], \"configuration\": " + value + "}"))
            );
        }
    }

    private static void assertRejected(String message, ThrowingRunnable runnable) {
        ParsingException e = assertThrows(message, ParsingException.class, runnable::run);
        assertTrue(e.getMessage(), e.getMessage().contains("expecting token of type [START_OBJECT]"));
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static MLAddMemoriesInput addMemories(String json) throws IOException {
        return MLAddMemoriesInput.parse(parser(json), "container-id", null);
    }

    private static XContentParser parser(String json) throws IOException {
        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(new NamedXContentRegistry(Collections.emptyList()), LoggingDeprecationHandler.INSTANCE, json);
        parser.nextToken();
        return parser;
    }
}
