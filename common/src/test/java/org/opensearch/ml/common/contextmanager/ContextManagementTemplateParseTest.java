/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.contextmanager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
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
import org.opensearch.ml.common.agent.MLAgent;

public class ContextManagementTemplateParseTest {

    @Test
    public void parse_NonObjectHooks_IsRejected() {
        for (String hooks : new String[] { "\"x\"", "[1]", "5" }) {
            assertRejected("{\"hooks\": " + hooks + "}", "START_OBJECT");
        }
    }

    @Test
    public void parse_NonArrayHook_IsRejected() {
        for (String hook : new String[] { "\"x\"", "null", "{}" }) {
            assertRejected("{\"hooks\": {\"PRE_LLM\": " + hook + "}}", "START_ARRAY");
        }
    }

    @Test
    public void parse_NonObjectManager_IsRejected() {
        for (String manager : new String[] { "\"x\"", "null", "[]" }) {
            assertRejected("{\"hooks\": {\"PRE_LLM\": [" + manager + "]}}", "START_OBJECT");
        }
    }

    @Test
    public void parse_NonObjectConfigOrActivation_IsRejected() {
        for (String field : new String[] { "config", "activation" }) {
            assertRejected("{\"hooks\": {\"PRE_LLM\": [{\"type\": \"SlidingWindowManager\", \"" + field + "\": \"x\"}]}}", "START_OBJECT");
        }
    }

    @Test
    public void parse_NonObjectTemplate_IsRejected() {
        assertRejected("\"x\"", "START_OBJECT");
    }

    @Test
    public void parse_NullHooksConfigAndActivation_AreNotSet() throws IOException {
        assertNull(parse("{\"name\": \"t\", \"hooks\": null}").getHooks());

        ContextManagerConfig manager = parse(
            "{\"hooks\": {\"PRE_LLM\": [{\"type\": \"SlidingWindowManager\", \"config\": null, \"activation\": null}]}}"
        ).getHooks().get("PRE_LLM").get(0);
        assertEquals("SlidingWindowManager", manager.getType());
        assertNull(manager.getConfig());
        assertNull(manager.getActivation());
    }

    @Test
    public void parse_ValidTemplate_KeepsConfigAndActivation() throws IOException {
        ContextManagementTemplate template = parse(
            "{\"name\": \"t\", \"hooks\": {\"PRE_LLM\": [{\"type\": \"SlidingWindowManager\", "
                + "\"activation\": {\"message_count_exceed\": 10}, \"config\": {\"max_messages\": 5}}]}}"
        );
        ContextManagerConfig manager = template.getHooks().get("PRE_LLM").get(0);
        assertEquals(Map.of("max_messages", 5), manager.getConfig());
        assertEquals(Map.of("message_count_exceed", 10), manager.getActivation());
        assertTrue(template.isValid());
    }

    @Test
    public void agentParse_NullContextManagement_IsNotSet() throws IOException {
        MLAgent agent = MLAgent.parse(parser("{\"name\": \"a\", \"type\": \"flow\", \"context_management\": null}"));
        assertNull(agent.getContextManagement());
    }

    @Test
    public void agentParse_NonObjectContextManagement_IsRejected() {
        ParsingException e = assertThrows(
            ParsingException.class,
            () -> MLAgent.parse(parser("{\"name\": \"a\", \"type\": \"flow\", \"context_management\": \"x\"}"))
        );
        assertTrue(e.getMessage(), e.getMessage().contains("START_OBJECT"));
    }

    private void assertRejected(String json, String expectedToken) {
        ParsingException e = assertThrows(json, ParsingException.class, () -> parse(json));
        assertTrue(e.getMessage(), e.getMessage().contains("expecting token of type [" + expectedToken + "]"));
    }

    private ContextManagementTemplate parse(String json) throws IOException {
        return ContextManagementTemplate.parse(parser(json));
    }

    private XContentParser parser(String json) throws IOException {
        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(new NamedXContentRegistry(Collections.emptyList()), LoggingDeprecationHandler.INSTANCE, json);
        parser.nextToken();
        return parser;
    }
}
