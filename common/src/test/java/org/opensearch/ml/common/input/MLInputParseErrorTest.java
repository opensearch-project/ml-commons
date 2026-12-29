/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Collections;

import org.junit.Test;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.common.ParsingException;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.dataset.remote.RemoteInferenceInputDataSet;
import org.opensearch.ml.common.input.execute.agent.AgentMLInput;
import org.opensearch.search.SearchModule;

public class MLInputParseErrorTest {

    @Test
    public void remoteInput_NonObjectParameters_IsRejected() {
        for (String value : new String[] { "[1]", "\"text\"", "5" }) {
            IllegalArgumentException e = assertThrows(
                value,
                IllegalArgumentException.class,
                () -> MLInput.parse(parser("{\"parameters\": " + value + "}"), "remote")
            );
            assertEquals("parameters must be an object", e.getMessage());
        }
    }

    @Test
    public void remoteInput_NonObjectDlq_IsRejected() {
        IllegalArgumentException e = assertThrows(
            IllegalArgumentException.class,
            () -> MLInput.parse(parser("{\"parameters\": {}, \"dlq\": [1]}"), "remote")
        );
        assertEquals("dlq must be an object", e.getMessage());
    }

    @Test
    public void agentInput_NonObjectParameters_IsRejected() {
        IllegalArgumentException e = assertThrows(
            IllegalArgumentException.class,
            () -> MLInput.parse(parser("{\"parameters\": [1]}"), "agent")
        );
        assertEquals("parameters must be an object", e.getMessage());
    }

    @Test
    public void jvmErrorFromInputConstructor_IsNotWrapped() throws IOException {
        XContentParser parser = mock(XContentParser.class);
        when(parser.currentToken()).thenThrow(new StackOverflowError("deep input"));
        when(parser.nextToken()).thenThrow(new StackOverflowError("deep input"));
        StackOverflowError e = assertThrows(StackOverflowError.class, () -> MLInput.parse(parser, "agent"));
        assertEquals("deep input", e.getMessage());
    }

    @Test
    public void agentInput_NullParameters_IsAccepted() throws IOException {
        MLInput input = MLInput.parse(parser("{\"parameters\": null, \"input\": \"question\"}"), "agent");
        assertTrue(input instanceof AgentMLInput);
        assertTrue(((RemoteInferenceInputDataSet) input.getInputDataset()).getParameters().isEmpty());
    }

    @Test
    public void agentInput_NonStringContextManagementName_IsReadAsText() throws IOException {
        AgentMLInput input = (AgentMLInput) MLInput
            .parse(parser("{\"parameters\": {\"question\": \"q\", \"context_management_name\": 5}}"), "agent");
        assertEquals("5", input.getContextManagementName());
        assertEquals("q", ((RemoteInferenceInputDataSet) input.getInputDataset()).getParameters().get("question"));
    }

    @Test
    public void agentInput_ParsingError_IsNotHidden() {
        // The constructor's own error reaches the caller instead of a NullPointerException from MLInput.parse.
        assertThrows(ParsingException.class, () -> MLInput.parse(parser("{\"input\": [1]}"), "agent"));
    }

    @Test
    public void remoteInput_NumberOverParserLimit_IsRejected() {
        String number = "9".repeat(1001);
        IllegalArgumentException e = assertThrows(
            IllegalArgumentException.class,
            () -> MLInput.parse(parser("{\"parameters\": {\"n\": " + number + "}}"), "remote")
        );
        assertTrue(e.getMessage(), e.getMessage().contains("Number value length (1001) exceeds the maximum allowed (1000"));
    }

    @Test
    public void agentInput_MalformedJson_IsBadRequest() {
        IllegalArgumentException e = assertThrows(
            IllegalArgumentException.class,
            () -> MLInput.parse(parser("{\"parameters\": {\"question\": }}"), "agent")
        );
        assertTrue(e.getMessage(), e.getMessage().contains("Unexpected character"));
    }

    @Test
    public void agentInput_TruncatedJson_IsBadRequest() {
        assertThrows(IllegalArgumentException.class, () -> MLInput.parse(parser("{\"parameters\": {\"question\": \"q\""), "agent"));
    }

    private XContentParser parser(String json) throws IOException {
        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(
                new NamedXContentRegistry(new SearchModule(Settings.EMPTY, Collections.emptyList()).getNamedXContents()),
                null,
                json
            );
        parser.nextToken();
        return parser;
    }
}
