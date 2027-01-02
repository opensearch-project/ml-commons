/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.contextmanager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;

import org.junit.Test;
import org.opensearch.common.xcontent.json.JsonXContent;
import org.opensearch.core.common.ParsingException;
import org.opensearch.core.xcontent.DeprecationHandler;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;

public class ContextManagementTemplateInputValidationTest {

    // Request body format from the public docs: activation nested inside config.
    private static final String DOCS_EXAMPLE = "{\"description\":\"%s\",\"hooks\":{"
        + "\"POST_TOOL\":[{\"type\":\"ToolsOutputTruncateManager\",\"config\":{\"max_output_length\":100000}}],"
        + "\"PRE_LLM\":[{\"type\":%s,\"config\":{\"max_messages\":6,\"activation\":{\"tokens_exceed\":200000}}}]}}";

    private static ContextManagementTemplate parse(String json) throws IOException {
        XContentParser parser = JsonXContent.jsonXContent
            .createParser(NamedXContentRegistry.EMPTY, DeprecationHandler.IGNORE_DEPRECATIONS, json);
        parser.nextToken();
        return ContextManagementTemplate.parse(parser).toBuilder().name("test_template").build();
    }

    private static String body(String description, String type) {
        return String.format(DOCS_EXAMPLE, description, type);
    }

    @Test
    public void docsExample_isValid() throws IOException {
        ContextManagementTemplate template = parse(body("Sliding window", "\"SlidingWindowManager\""));
        assertTrue(template.isValid());
        assertNull(template.validateRequestInput());
    }

    @Test
    public void descriptionAtLimit_isValid() throws IOException {
        String description = "a".repeat(ContextManagementTemplate.MAX_DESCRIPTION_LENGTH);
        assertNull(parse(body(description, "\"SlidingWindowManager\"")).validateRequestInput());
    }

    @Test
    public void oversizedDescription_isRejected() throws IOException {
        String description = "a".repeat(ContextManagementTemplate.MAX_DESCRIPTION_LENGTH + 1);
        String error = parse(body(description, "\"SlidingWindowManager\"")).validateRequestInput();
        assertEquals("Invalid context management description: must be at most 1000 characters", error);
    }

    @Test
    public void integerManagerType_isRejectedAtParse() {
        assertThrows(ParsingException.class, () -> parse(body("ok", "5000")));
    }

    @Test
    public void nonStringDescription_isRejectedAtParse() {
        String json = "{\"description\":12345,\"hooks\":{\"PRE_LLM\":[{\"type\":\"SlidingWindowManager\"}]}}";
        assertThrows(ParsingException.class, () -> parse(json));
    }

    @Test
    public void unsupportedManagerType_isRejected() throws IOException {
        String error = parse(body("ok", "\"<script>NotAManager</script>\"")).validateRequestInput();
        assertEquals(
            "Invalid context manager type: must be one of "
                + "[ConversationManager, SlidingWindowManager, SummarizationManager, ToolsOutputTruncateManager]",
            error
        );
        // user input is not echoed back
        assertFalse(error.contains("NotAManager"));
    }
}
