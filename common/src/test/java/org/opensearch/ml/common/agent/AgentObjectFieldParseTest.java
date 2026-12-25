/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.agent;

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
import org.opensearch.ml.common.transport.agent.MLAgentUpdateInput;

public class AgentObjectFieldParseTest {

    private static final String[] NON_OBJECTS = { "\"abc\"", "[\"a\"]", "5" };

    @Test
    public void agent_NonObjectParameters_IsRejected() {
        for (String value : NON_OBJECTS) {
            assertRejected(
                value,
                () -> MLAgent.parseFromUserInput(parser("{\"name\": \"a\", \"type\": \"flow\", \"parameters\": " + value + "}"))
            );
        }
    }

    @Test
    public void tool_NonObjectField_IsRejected() {
        for (String field : new String[] { "parameters", "attributes", "config", "runtime_resources" }) {
            for (String value : NON_OBJECTS) {
                assertRejected(
                    field + "=" + value,
                    () -> MLToolSpec.parse(parser("{\"type\": \"ListIndexTool\", \"" + field + "\": " + value + "}"))
                );
            }
        }
    }

    @Test
    public void llm_NonObjectParameters_IsRejected() {
        for (String value : NON_OBJECTS) {
            assertRejected(value, () -> LLMSpec.parse(parser("{\"model_id\": \"m\", \"parameters\": " + value + "}")));
        }
    }

    @Test
    public void modelSpec_NonObjectModelParameters_IsRejected() {
        for (String value : NON_OBJECTS) {
            assertRejected(
                value,
                () -> MLAgentModelSpec
                    .parse(parser("{\"model_id\": \"m\", \"model_provider\": \"bedrock/converse\", \"model_parameters\": " + value + "}"))
            );
        }
    }

    @Test
    public void updateInput_NonObjectParameters_IsRejected() {
        for (String value : NON_OBJECTS) {
            assertRejected(value, () -> MLAgentUpdateInput.parse(parser("{\"parameters\": " + value + "}")));
            assertRejected(
                value,
                () -> MLAgentUpdateInput.parse(parser("{\"llm\": {\"model_id\": \"m\", \"parameters\": " + value + "}}"))
            );
        }
    }

    @Test
    public void objectFields_AreKept() throws IOException {
        MLAgent agent = MLAgent
            .parseFromUserInput(
                parser(
                    "{\"name\": \"a\", \"type\": \"flow\", \"parameters\": {\"k\": \"v\"},"
                        + " \"tools\": [{\"type\": \"ListIndexTool\", \"parameters\": {\"p\": \"q\"}, \"config\": {\"c\": \"d\"}}]}"
                )
            );
        assertEquals(Map.of("k", "v"), agent.getParameters());
        assertEquals(Map.of("p", "q"), agent.getTools().get(0).getParameters());
        assertEquals(Map.of("c", "d"), agent.getTools().get(0).getConfigMap());

        MLAgentUpdateInput update = MLAgentUpdateInput.parse(parser("{\"parameters\": {\"k\": \"v\"}}"));
        assertEquals(Map.of("k", "v"), update.getParameters());
    }

    @Test
    public void nullFields_AreAccepted() throws IOException {
        MLAgent agent = MLAgent
            .parseFromUserInput(
                parser(
                    "{\"name\": \"a\", \"type\": \"flow\", \"parameters\": null, \"tools\": [{\"type\": \"ListIndexTool\", \"parameters\": null}]}"
                )
            );
        assertTrue(agent.getParameters() == null || agent.getParameters().isEmpty());
        assertEquals("ListIndexTool", agent.getTools().get(0).getType());
        Map<String, String> parameters = MLAgentUpdateInput.parse(parser("{\"parameters\": null}")).getParameters();
        assertTrue(parameters == null || parameters.isEmpty());
    }

    private static void assertRejected(String message, ThrowingRunnable runnable) {
        ParsingException e = assertThrows(message, ParsingException.class, runnable::run);
        assertTrue(e.getMessage(), e.getMessage().contains("expecting token of type [START_OBJECT]"));
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static XContentParser parser(String json) throws IOException {
        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(new NamedXContentRegistry(Collections.emptyList()), LoggingDeprecationHandler.INSTANCE, json);
        parser.nextToken();
        return parser;
    }
}
