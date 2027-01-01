/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.agent;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.opensearch.ml.common.MLAgentType;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.input.execute.agent.AgentInput;
import org.opensearch.ml.common.input.execute.agent.ContentBlock;
import org.opensearch.ml.common.input.execute.agent.ContentType;
import org.opensearch.ml.common.input.execute.agent.DocumentContent;
import org.opensearch.ml.common.input.execute.agent.ImageContent;
import org.opensearch.ml.common.input.execute.agent.Message;
import org.opensearch.ml.common.input.execute.agent.SourceType;
import org.opensearch.ml.common.input.execute.agent.ToolCall;
import org.opensearch.ml.common.input.execute.agent.VideoContent;
import org.opensearch.ml.common.model.FinishReasonKind;
import org.opensearch.ml.common.utils.StringUtils;

public class OpenaiV1ChatCompletionsModelProviderTest {

    private OpenaiV1ChatCompletionsModelProvider provider;

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Before
    public void setUp() {
        provider = new OpenaiV1ChatCompletionsModelProvider();
    }

    @Test
    public void testGetLLMInterface() {
        // Act
        String result = provider.getLLMInterface();

        // Assert
        assertEquals("openai/v1/chat/completions", result);
    }

    @Test
    public void testCreateConnector_WithFullParameters() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_api_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("temperature", "0.7");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert
        assertNotNull(connector);
        assertTrue(connector instanceof HttpConnector);
        HttpConnector httpConnector = (HttpConnector) connector;
        assertEquals("Auto-generated OpenAI connector for Agent", httpConnector.getName());
        assertEquals("Auto-generated connector for OpenAI Chat Completions API", httpConnector.getDescription());
        assertEquals("http", httpConnector.getProtocol());
        assertEquals(modelId, httpConnector.getParameters().get("model"));
        assertEquals("0.7", httpConnector.getParameters().get("temperature"));
        assertNotNull(httpConnector.getActions());
        assertEquals(1, httpConnector.getActions().size());
    }

    @Test
    public void testCreateConnector_WithDefaultParameters() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        // Act
        Connector connector = provider.createConnector(modelId, credential, null);

        // Assert
        assertNotNull(connector);
        assertTrue(connector instanceof HttpConnector);
        HttpConnector httpConnector = (HttpConnector) connector;
        assertEquals(modelId, httpConnector.getParameters().get("model"));
    }

    @Test
    public void testCreateConnector_WithNullCredential() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> modelParameters = new HashMap<>();

        // Act
        Connector connector = provider.createConnector(modelId, null, modelParameters);

        // Assert
        assertNotNull(connector);
        assertTrue(connector instanceof HttpConnector);
        HttpConnector httpConnector = (HttpConnector) connector;
        assertNotNull(httpConnector.getCredential());
    }

    @Test
    public void testCreateConnector_WithEmptyCredential() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        Map<String, String> modelParameters = new HashMap<>();

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert
        assertNotNull(connector);
        assertTrue(connector instanceof HttpConnector);
    }

    @Test
    public void testCreateModelInput() {
        // Arrange
        String modelName = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");
        Connector connector = provider.createConnector(modelName, credential, null);

        // Act
        var modelInput = provider.createModelInput(modelName, connector, null);

        // Assert
        assertNotNull(modelInput);
        assertEquals("Auto-generated model for " + modelName, modelInput.getModelName());
        assertEquals(connector, modelInput.getConnector());
    }

    @Test
    public void testMapTextInput_ConversationalAgent() {
        // Arrange
        String text = "Hello, how are you?";

        // Act
        Map<String, String> result = provider.mapTextInput(text, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"content\":\"Hello, how are you?\""));
    }

    @Test
    public void testMapTextInput_PlanExecuteAndReflect() {
        // Arrange
        String text = "Test prompt";

        // Act
        Map<String, String> result = provider.mapTextInput(text, MLAgentType.PLAN_EXECUTE_AND_REFLECT);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("${parameters.prompt}"));
    }

    @Test
    public void testMapTextInput_WithSpecialCharacters() {
        // Arrange
        String text = "Text with \"quotes\" and \n newlines";

        // Act
        Map<String, String> result = provider.mapTextInput(text, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\\\""));
        assertTrue(body.contains("\\n"));
    }

    @Test
    public void testMapContentBlocks_TextOnly() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Hello world");
        blocks.add(textBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"type\":\"text\""));
        assertTrue(body.contains("\"text\":\"Hello world\""));
    }

    @Test
    public void testMapContentBlocks_ImageWithBase64() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.BASE64, "png", "base64encodeddata");
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"type\":\"image_url\""));
        assertTrue(body.contains("\"image_url\""));
        assertTrue(body.contains("data:image/png;base64,"));
        assertTrue(body.contains("base64encodeddata"));
    }

    @Test
    public void testMapContentBlocks_ImageWithURL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.URL, "jpeg", "https://example.com/image.jpg");
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"type\":\"image_url\""));
        assertTrue(body.contains("\"image_url\""));
        // URL is escaped in JSON, so check for parts that would be present
        assertTrue(body.contains("example.com") || body.contains("image.jpg"));
    }

    @Test
    public void testMapContentBlocks_VideoWithBase64() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock videoBlock = new ContentBlock();
        videoBlock.setType(ContentType.VIDEO);
        VideoContent video = new VideoContent(SourceType.BASE64, "mp4", "base64videodata");
        videoBlock.setVideo(video);
        blocks.add(videoBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for VIDEO content type");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("Video content is not supported"));
        }
    }

    @Test
    public void testMapContentBlocks_VideoWithURL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock videoBlock = new ContentBlock();
        videoBlock.setType(ContentType.VIDEO);
        VideoContent video = new VideoContent(SourceType.URL, "mp4", "https://example.com/video.mp4");
        videoBlock.setVideo(video);
        blocks.add(videoBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for VIDEO content type");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("Video content is not supported"));
        }
    }

    @Test
    public void testMapContentBlocks_DocumentWithBase64() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock docBlock = new ContentBlock();
        docBlock.setType(ContentType.DOCUMENT);
        DocumentContent doc = new DocumentContent(SourceType.BASE64, "pdf", "base64pdfdata");
        docBlock.setDocument(doc);
        blocks.add(docBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for DOCUMENT content type");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("Document content is not supported"));
        }
    }

    @Test
    public void testMapContentBlocks_DocumentWithURL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock docBlock = new ContentBlock();
        docBlock.setType(ContentType.DOCUMENT);
        DocumentContent doc = new DocumentContent(SourceType.URL, "pdf", "https://example.com/doc.pdf");
        docBlock.setDocument(doc);
        blocks.add(docBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for DOCUMENT content type");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("Document content is not supported"));
        }
    }

    @Test
    public void testMapContentBlocks_MultipleBlocks() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();

        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Describe this image:");
        blocks.add(textBlock);

        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.BASE64, "png", "imagedata");
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"text\":\"Describe this image:\""));
        assertTrue(body.contains("\"type\":\"image_url\""));
    }

    @Test
    public void testMapContentBlocks_EmptyList() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
    }

    @Test
    public void testMapContentBlocks_NullList() {
        // Act
        Map<String, String> result = provider.mapContentBlocks(null, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
    }

    @Test
    public void testMapMessages_SingleMessage() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        List<ContentBlock> content = new ArrayList<>();
        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Hello");
        content.add(textBlock);

        Message message = new Message("user", content);
        messages.add(message);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"type\":\"text\""));
        assertTrue(body.contains("\"text\":\"Hello\""));
    }

    @Test
    public void testMapMessages_MultipleMessages() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("Hello");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("Hi there!");
        assistantContent.add(assistantBlock);
        messages.add(new Message("assistant", assistantContent));

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"role\":\"assistant\""));
        assertTrue(result.containsKey("no_escape_params"));
    }

    @Test
    public void testMapMessages_EmptyList() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
    }

    @Test
    public void testMapMessages_NullList() {
        // Act
        Map<String, String> result = provider.mapMessages(null, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
    }

    @Test
    public void testMapMessages_WithNoEscapeParams() {
        // Arrange
        List<Message> messages = new ArrayList<>();
        List<ContentBlock> content = new ArrayList<>();
        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Test");
        content.add(textBlock);
        messages.add(new Message("user", content));

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("no_escape_params"));
        String noEscapeParams = result.get("no_escape_params");
        assertTrue(noEscapeParams.contains("_chat_history"));
        assertTrue(noEscapeParams.contains("_tools"));
        assertTrue(noEscapeParams.contains("_interactions"));
        assertTrue(noEscapeParams.contains("tool_configs"));
        assertTrue(noEscapeParams.contains("body"));
    }

    @Test
    public void testCreateConnector_VerifyRetryConfiguration() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        // Act
        Connector connector = provider.createConnector(modelId, credential, null);

        // Assert
        assertTrue(connector instanceof HttpConnector);
        HttpConnector httpConnector = (HttpConnector) connector;
        assertNotNull(httpConnector.getConnectorClientConfig());
        assertEquals(Integer.valueOf(3), httpConnector.getConnectorClientConfig().getMaxRetryTimes());
    }

    @Test
    public void testCreateConnector_VerifyHeaders() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        // Act
        Connector connector = provider.createConnector(modelId, credential, null);

        // Assert
        assertTrue(connector instanceof HttpConnector);
        HttpConnector httpConnector = (HttpConnector) connector;
        assertNotNull(httpConnector.getActions());
        assertEquals(1, httpConnector.getActions().size());
        var action = httpConnector.getActions().get(0);
        assertNotNull(action.getHeaders());
        assertTrue(action.getHeaders().containsKey("Content-Type"));
        assertEquals("application/json", action.getHeaders().get("Content-Type"));
        assertTrue(action.getHeaders().containsKey("Authorization"));
        assertTrue(action.getHeaders().get("Authorization").contains("${credential.openai_api_key}"));
    }

    @Test
    public void testCreateConnector_VerifyURL() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        // Act
        Connector connector = provider.createConnector(modelId, credential, null);

        // Assert
        assertTrue(connector instanceof HttpConnector);
        HttpConnector httpConnector = (HttpConnector) connector;
        assertNotNull(httpConnector.getActions());
        assertEquals(1, httpConnector.getActions().size());
        var action = httpConnector.getActions().get(0);
        assertEquals("https://api.openai.com/v1/chat/completions", action.getUrl());
        assertEquals("POST", action.getMethod());
    }

    @Test
    public void testMapAgentInput_TextInput() {
        // Arrange
        String text = "Hello, how are you?";
        AgentInput agentInput = new AgentInput();
        agentInput.setInput(text);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"content\":\"Hello, how are you?\""));
    }

    @Test
    public void testMapAgentInput_ContentBlocksInput() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Test content");
        blocks.add(textBlock);

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(blocks);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"text\":\"Test content\""));
    }

    @Test
    public void testMapAgentInput_MessagesInput() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        List<ContentBlock> content = new ArrayList<>();
        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Hello");
        content.add(textBlock);

        Message message = new Message("user", content);
        messages.add(message);

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(messages);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"text\":\"Hello\""));
        assertTrue(result.containsKey("no_escape_params"));
    }

    @Test
    public void testMapAgentInput_NullAgentInput() {
        // Act & Assert
        try {
            provider.mapAgentInput(null, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for null AgentInput");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("AgentInput and its input field cannot be null"));
        }
    }

    @Test
    public void testMapAgentInput_NullInputField() {
        // Arrange
        AgentInput agentInput = new AgentInput();
        agentInput.setInput(null);

        // Act & Assert
        try {
            provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for null input field");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("AgentInput and its input field cannot be null"));
        }
    }

    @Test
    public void testMapAgentInput_ContentBlocksWithMultipleTypes() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();

        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("Describe this image:");
        blocks.add(textBlock);

        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.BASE64, "png", "base64data");
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(blocks);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"text\":\"Describe this image:\""));
        assertTrue(body.contains("\"type\":\"image_url\""));
        assertTrue(body.contains("data:image/png;base64,"));
    }

    @Test
    public void testMapAgentInput_MessagesWithMultipleRoles() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What is AI?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("AI stands for Artificial Intelligence.");
        assistantContent.add(assistantBlock);
        messages.add(new Message("assistant", assistantContent));

        List<ContentBlock> userContent2 = new ArrayList<>();
        ContentBlock userBlock2 = new ContentBlock();
        userBlock2.setType(ContentType.TEXT);
        userBlock2.setText("Tell me more.");
        userContent2.add(userBlock2);
        messages.add(new Message("user", userContent2));

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(messages);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"role\":\"assistant\""));
        assertTrue(body.contains("What is AI?"));
        assertTrue(body.contains("AI stands for Artificial Intelligence."));
        assertTrue(body.contains("Tell me more."));
    }

    @Test
    public void testMapAgentInput_TextInputWithPlanExecuteAndReflect() {
        // Arrange
        String text = "Test prompt";
        AgentInput agentInput = new AgentInput();
        agentInput.setInput(text);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.PLAN_EXECUTE_AND_REFLECT);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("${parameters.prompt}"));
    }

    @Test
    public void testMapAgentInput_ContentBlocksWithVideo() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock videoBlock = new ContentBlock();
        videoBlock.setType(ContentType.VIDEO);
        VideoContent video = new VideoContent(SourceType.BASE64, "mp4", "base64videodata");
        videoBlock.setVideo(video);
        blocks.add(videoBlock);

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(blocks);

        // Act & Assert
        try {
            provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for VIDEO content type");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("Video content is not supported"));
        }
    }

    @Test
    public void testMapAgentInput_ContentBlocksWithDocument() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock docBlock = new ContentBlock();
        docBlock.setType(ContentType.DOCUMENT);
        DocumentContent doc = new DocumentContent(SourceType.BASE64, "pdf", "base64pdfdata");
        docBlock.setDocument(doc);
        blocks.add(docBlock);

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(blocks);

        // Act & Assert
        try {
            provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for DOCUMENT content type");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("Document content is not supported"));
        }
    }

    @Test
    public void testMapAgentInput_EmptyContentBlocks() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        AgentInput agentInput = new AgentInput();
        agentInput.setInput(blocks);

        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Input type not supported. Expected String, List<ContentBlock>, or List<Message>");

        // Act
        provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);
    }

    @Test
    public void testMapAgentInput_EmptyMessages() {
        // Arrange
        List<Message> messages = new ArrayList<>();
        AgentInput agentInput = new AgentInput();
        agentInput.setInput(messages);

        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Input type not supported. Expected String, List<ContentBlock>, or List<Message>");

        // Act
        provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);
    }

    @Test
    public void testMapContentBlocks_ImageWithDifferentFormats() {
        // Test different image formats
        String[] formats = { "png", "jpeg", "jpg", "gif", "webp" };
        for (String format : formats) {
            // Arrange
            List<ContentBlock> blocks = new ArrayList<>();
            ContentBlock imageBlock = new ContentBlock();
            imageBlock.setType(ContentType.IMAGE);
            ImageContent image = new ImageContent(SourceType.BASE64, format, "base64data");
            imageBlock.setImage(image);
            blocks.add(imageBlock);

            // Act
            Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

            // Assert
            assertNotNull(result);
            String body = result.get("body");
            assertTrue("Format " + format + " should be supported", body.contains("data:image/" + format + ";base64,"));
        }
    }

    @Test
    public void testMapMessages_WithImageContent() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        List<ContentBlock> content = new ArrayList<>();
        ContentBlock textBlock = new ContentBlock();
        textBlock.setType(ContentType.TEXT);
        textBlock.setText("What's in this image?");
        content.add(textBlock);

        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.BASE64, "png", "imagedata");
        imageBlock.setImage(image);
        content.add(imageBlock);

        Message message = new Message("user", content);
        messages.add(message);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"text\":\"What's in this image?\""));
        assertTrue(body.contains("\"type\":\"image_url\""));
    }

    @Test
    public void testMapMessages_WithToolCalls() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // User message
        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What's the weather in Seattle?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        // Assistant message with tool call
        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("Let me check the weather for you.");
        assistantContent.add(assistantBlock);

        Message assistantMessage = new Message("assistant", assistantContent);
        List<ToolCall> toolCalls = new ArrayList<>();
        ToolCall.ToolFunction function = new ToolCall.ToolFunction("get_weather", "{\"location\":\"Seattle, WA\"}");
        ToolCall toolCall = new ToolCall("call_123", "function", function);
        toolCalls.add(toolCall);
        assistantMessage.setToolCalls(toolCalls);
        messages.add(assistantMessage);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"role\":\"assistant\""));
        assertTrue(body.contains("\"tool_calls\""));
        assertTrue(body.contains("\"id\":\"call_123\""));
        assertTrue(body.contains("\"type\":\"function\""));
        assertTrue(body.contains("\"name\":\"get_weather\""));
        assertTrue(body.contains("\"arguments\""));
        assertTrue(body.contains("location"));
        assertTrue(body.contains("Seattle"));
    }

    @Test
    public void testMapMessages_WithToolResult() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // User message
        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What's the weather?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        // Assistant message with tool call
        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("Checking weather...");
        assistantContent.add(assistantBlock);

        Message assistantMessage = new Message("assistant", assistantContent);
        List<ToolCall> toolCalls = new ArrayList<>();
        ToolCall.ToolFunction function = new ToolCall.ToolFunction("get_weather", "{\"location\":\"Seattle\"}");
        ToolCall toolCall = new ToolCall("call_123", "function", function);
        toolCalls.add(toolCall);
        assistantMessage.setToolCalls(toolCalls);
        messages.add(assistantMessage);

        // Tool result message
        List<ContentBlock> toolContent = new ArrayList<>();
        ContentBlock toolBlock = new ContentBlock();
        toolBlock.setType(ContentType.TEXT);
        toolBlock.setText("{\"temperature\":\"65F\",\"condition\":\"sunny\"}");
        toolContent.add(toolBlock);

        Message toolMessage = new Message("tool", toolContent);
        toolMessage.setToolCallId("call_123");
        messages.add(toolMessage);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"role\":\"tool\""));
        assertTrue(body.contains("\"tool_call_id\":\"call_123\""));
        assertTrue(body.contains("temperature"));
        assertTrue(body.contains("65F"));
    }

    @Test
    public void testMapMessages_WithMultipleToolCalls() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // Assistant message with multiple tool calls
        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("Let me check both locations.");
        assistantContent.add(assistantBlock);

        Message assistantMessage = new Message("assistant", assistantContent);
        List<ToolCall> toolCalls = new ArrayList<>();

        ToolCall.ToolFunction function1 = new ToolCall.ToolFunction("get_weather", "{\"location\":\"Seattle\"}");
        ToolCall toolCall1 = new ToolCall("call_123", "function", function1);
        toolCalls.add(toolCall1);

        ToolCall.ToolFunction function2 = new ToolCall.ToolFunction("get_weather", "{\"location\":\"Portland\"}");
        ToolCall toolCall2 = new ToolCall("call_456", "function", function2);
        toolCalls.add(toolCall2);

        assistantMessage.setToolCalls(toolCalls);
        messages.add(assistantMessage);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"tool_calls\""));
        assertTrue(body.contains("\"id\":\"call_123\""));
        assertTrue(body.contains("\"id\":\"call_456\""));
        assertTrue(body.contains("Seattle"));
        assertTrue(body.contains("Portland"));
    }

    @Test
    public void testMapMessages_WithToolCallsAndResults() {
        // Arrange - Complete conversation with tool usage
        List<Message> messages = new ArrayList<>();

        // 1. User asks question
        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What's the weather in Seattle?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        // 2. Assistant decides to use tool
        List<ContentBlock> assistantContent1 = new ArrayList<>();
        ContentBlock assistantBlock1 = new ContentBlock();
        assistantBlock1.setType(ContentType.TEXT);
        assistantBlock1.setText("Let me check the weather for you.");
        assistantContent1.add(assistantBlock1);

        Message assistantMessage1 = new Message("assistant", assistantContent1);
        List<ToolCall> toolCalls = new ArrayList<>();
        ToolCall.ToolFunction function = new ToolCall.ToolFunction("get_weather", "{\"location\":\"Seattle, WA\"}");
        ToolCall toolCall = new ToolCall("call_123", "function", function);
        toolCalls.add(toolCall);
        assistantMessage1.setToolCalls(toolCalls);
        messages.add(assistantMessage1);

        // 3. Tool result
        List<ContentBlock> toolContent = new ArrayList<>();
        ContentBlock toolBlock = new ContentBlock();
        toolBlock.setType(ContentType.TEXT);
        toolBlock.setText("{\"temperature\":\"65F\",\"condition\":\"partly cloudy\"}");
        toolContent.add(toolBlock);

        Message toolMessage = new Message("tool", toolContent);
        toolMessage.setToolCallId("call_123");
        messages.add(toolMessage);

        // 4. Assistant provides final answer
        List<ContentBlock> assistantContent2 = new ArrayList<>();
        ContentBlock assistantBlock2 = new ContentBlock();
        assistantBlock2.setType(ContentType.TEXT);
        assistantBlock2.setText("The weather in Seattle is 65F and partly cloudy.");
        assistantContent2.add(assistantBlock2);
        messages.add(new Message("assistant", assistantContent2));

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");

        // Verify all messages are present
        assertTrue(body.contains("What's the weather in Seattle?"));
        assertTrue(body.contains("Let me check the weather for you."));
        assertTrue(body.contains("\"tool_calls\""));
        assertTrue(body.contains("\"id\":\"call_123\""));
        assertTrue(body.contains("\"role\":\"tool\""));
        assertTrue(body.contains("\"tool_call_id\":\"call_123\""));
        assertTrue(body.contains("The weather in Seattle is 65F and partly cloudy."));
    }

    @Test
    public void testMapAgentInput_WithToolCalls() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What's the weather?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("Checking...");
        assistantContent.add(assistantBlock);

        Message assistantMessage = new Message("assistant", assistantContent);
        List<ToolCall> toolCalls = new ArrayList<>();
        ToolCall.ToolFunction function = new ToolCall.ToolFunction("get_weather", "{\"location\":\"Seattle\"}");
        ToolCall toolCall = new ToolCall("call_123", "function", function);
        toolCalls.add(toolCall);
        assistantMessage.setToolCalls(toolCalls);
        messages.add(assistantMessage);

        AgentInput agentInput = new AgentInput();
        agentInput.setInput(messages);

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"tool_calls\""));
        assertTrue(body.contains("\"id\":\"call_123\""));
        assertTrue(body.contains("\"name\":\"get_weather\""));
    }

    // ==================== Tests for parseToUnifiedMessage ====================

    @Test
    public void testParseResponseMessage_TextContent() {
        String json = "{\"role\":\"assistant\",\"content\":\"Hello world\"}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals("assistant", result.getRole());
        assertNotNull(result.getContent());
        assertEquals(1, result.getContent().size());
        assertEquals(ContentType.TEXT, result.getContent().get(0).getType());
        assertEquals("Hello world", result.getContent().get(0).getText());
        assertNull(result.getToolCalls());
    }

    @Test
    public void testParseResponseMessage_ToolCalls() {
        String json = "{\"role\":\"assistant\",\"content\":null,\"tool_calls\":["
            + "{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"search\",\"arguments\":\"{\\\"q\\\":\\\"test\\\"}\"}}]}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals("assistant", result.getRole());
        assertNull(result.getContent()); // null content
        assertNotNull(result.getToolCalls());
        assertEquals(1, result.getToolCalls().size());
        assertEquals("call_1", result.getToolCalls().get(0).getId());
        assertEquals("function", result.getToolCalls().get(0).getType());
        assertEquals("search", result.getToolCalls().get(0).getFunction().getName());
    }

    @Test
    public void testParseResponseMessage_TextAndToolCalls() {
        String json = "{\"role\":\"assistant\",\"content\":\"Let me check\",\"tool_calls\":["
            + "{\"id\":\"call_2\",\"type\":\"function\",\"function\":{\"name\":\"lookup\",\"arguments\":\"{}\"}}]}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals(1, result.getContent().size());
        assertEquals("Let me check", result.getContent().get(0).getText());
        assertEquals(1, result.getToolCalls().size());
        assertEquals("lookup", result.getToolCalls().get(0).getFunction().getName());
    }

    @Test
    public void testParseResponseMessage_ToolResult() {
        String json = "{\"role\":\"tool\",\"content\":\"Result data\",\"tool_call_id\":\"call_1\"}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals("tool", result.getRole());
        assertEquals("call_1", result.getToolCallId());
        assertEquals(1, result.getContent().size());
        assertEquals("Result data", result.getContent().get(0).getText());
    }

    @Test
    public void testParseResponseMessage_NullContent() {
        // OpenAI can return null content with no tool_calls — should return null
        String json = "{\"role\":\"assistant\",\"content\":null}";
        Message result = provider.parseToUnifiedMessage(json);
        assertNull(result);
    }

    @Test
    public void testParseResponseMessage_EmptyContent() {
        String json = "{\"role\":\"assistant\",\"content\":\"\"}";
        Message result = provider.parseToUnifiedMessage(json);
        assertNull(result); // empty string content treated as empty
    }

    @Test
    public void testParseResponseMessage_DefaultRole() {
        // No role specified — should default to "assistant"
        String json = "{\"content\":\"Hello\"}";
        Message result = provider.parseToUnifiedMessage(json);
        assertNotNull(result);
        assertEquals("assistant", result.getRole());
    }

    // ==================== Tests for extractMessageFromResponse ====================

    @Test
    public void testExtractMessageFromResponse_ValidOpenAIResponse() {
        // Arrange
        Map<String, Object> message = new HashMap<>();
        message.put("role", "assistant");
        message.put("content", "Hello world");

        Map<String, Object> choice = new HashMap<>();
        choice.put("message", message);
        choice.put("index", 0);

        List<Map<String, Object>> choices = new ArrayList<>();
        choices.add(choice);

        Map<String, Object> responseData = new HashMap<>();
        responseData.put("choices", choices);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNotNull(result);
        assertTrue(result.contains("\"role\":\"assistant\""));
        assertTrue(result.contains("\"content\":\"Hello world\""));
    }

    @Test
    public void testExtractMessageFromResponse_NullResponseData() {
        // Act
        String result = provider.extractMessageFromResponse(null);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_MissingChoices() {
        // Arrange
        Map<String, Object> responseData = new HashMap<>();

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_EmptyChoices() {
        // Arrange
        Map<String, Object> responseData = new HashMap<>();
        responseData.put("choices", new ArrayList<>());

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_ChoicesNotList() {
        // Arrange
        Map<String, Object> responseData = new HashMap<>();
        responseData.put("choices", "not a list");

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_FirstChoiceNotMap() {
        // Arrange
        List<Object> choices = new ArrayList<>();
        choices.add("not a map");

        Map<String, Object> responseData = new HashMap<>();
        responseData.put("choices", choices);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_MissingMessage() {
        // Arrange
        Map<String, Object> choice = new HashMap<>();
        choice.put("index", 0);

        List<Map<String, Object>> choices = new ArrayList<>();
        choices.add(choice);

        Map<String, Object> responseData = new HashMap<>();
        responseData.put("choices", choices);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_WithToolCalls() {
        // Arrange
        List<Map<String, Object>> toolCalls = new ArrayList<>();
        Map<String, Object> toolCall = new HashMap<>();
        toolCall.put("id", "call_123");
        toolCall.put("type", "function");
        Map<String, String> function = new HashMap<>();
        function.put("name", "get_weather");
        function.put("arguments", "{\"location\":\"Seattle\"}");
        toolCall.put("function", function);
        toolCalls.add(toolCall);

        Map<String, Object> message = new HashMap<>();
        message.put("role", "assistant");
        message.put("content", "Let me check the weather");
        message.put("tool_calls", toolCalls);

        Map<String, Object> choice = new HashMap<>();
        choice.put("message", message);

        List<Map<String, Object>> choices = new ArrayList<>();
        choices.add(choice);

        Map<String, Object> responseData = new HashMap<>();
        responseData.put("choices", choices);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNotNull(result);
        assertTrue(result.contains("\"role\":\"assistant\""));
        assertTrue(result.contains("tool_calls"));
        assertTrue(result.contains("get_weather"));
    }

    // ==================== Tests for inference config parameters ====================

    @Test
    public void testCreateConnector_InferenceParams_SubstitutesToValidJson() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("max_tokens", "100");
        modelParameters.put("temperature", "0.5");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert — perform actual template substitution
        HttpConnector httpConnector = (HttpConnector) connector;
        String requestBody = httpConnector.getActions().get(0).getRequestBody();
        Map<String, String> params = new HashMap<>(httpConnector.getParameters());
        params.put("body", "{\"role\":\"user\",\"content\":\"hi\"}");
        org.apache.commons.text.StringSubstitutor sub = new org.apache.commons.text.StringSubstitutor(params, "${parameters.", "}");
        sub.setEnableUndefinedVariableException(false);
        String resolved = sub.replace(requestBody);

        assertTrue(resolved.contains("\"max_completion_tokens\":100"));
        assertTrue(resolved.contains("\"temperature\":0.5"));
        assertFalse(resolved.contains("top_p"));
    }

    @Test
    public void testCreateConnector_WithTopP_SubstitutesToValidJson() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("max_tokens", "100");
        modelParameters.put("temperature", "0.8");
        modelParameters.put("top_p", "0.9");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert — substitution and parse
        HttpConnector httpConnector = (HttpConnector) connector;
        String requestBody = httpConnector.getActions().get(0).getRequestBody();
        Map<String, String> params = new HashMap<>(httpConnector.getParameters());
        params.put("body", "{\"role\":\"user\",\"content\":\"hi\"}");
        org.apache.commons.text.StringSubstitutor sub = new org.apache.commons.text.StringSubstitutor(params, "${parameters.", "}");
        sub.setEnableUndefinedVariableException(false);
        String resolved = sub.replace(requestBody);

        assertTrue(resolved.contains("\"max_completion_tokens\":100"));
        assertTrue(resolved.contains("\"temperature\":0.8"));
        assertTrue(resolved.contains("\"top_p\": 0.9"));
    }

    @Test
    public void testCreateConnector_InvalidNumericParameter_ThrowsException() {
        // Arrange
        String modelId = "gpt-4o";
        Map<String, String> credential = new HashMap<>();
        credential.put("openai_api_key", "test_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("top_p", "0.9\", \"malicious\": \"value");

        // Act & Assert
        try {
            provider.createConnector(modelId, credential, modelParameters);
            fail("Should throw IllegalArgumentException for invalid numeric parameter");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("top_p"));
            assertTrue(e.getMessage().contains("must be a valid number"));
        }
    }

    @Test
    public void testCreateConnector_SystemPromptIsSentAsFirstMessage() {
        // Arrange
        Connector connector = provider.createConnector("gpt-4o", Map.of("openai_api_key", "test_key"), new HashMap<>());

        // Act
        List<Map<String, String>> messages = buildMessages(connector, "Only answer questions about cooking.");

        // Assert — the configured system prompt leads the messages array
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("Only answer questions about cooking.", messages.get(0).get("content"));
        assertEquals("user", messages.get(1).get("role"));
        assertEquals(2, messages.size());
    }

    @Test
    public void testCreateConnector_SystemPromptDefaultsWhenNotSet() {
        // Arrange — a direct _predict against the auto-created model runs without an agent runner and so
        // never sets system_prompt. An unfilled placeholder would be rejected by Connector#validatePayload,
        // which createPayload's caller runs and which buildMessages asserts below.
        Connector connector = provider.createConnector("gpt-4o", Map.of("openai_api_key", "test_key"), new HashMap<>());

        // Act
        List<Map<String, String>> messages = buildMessages(connector, null);

        // Assert
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("You are a helpful assistant", messages.get(0).get("content"));
    }

    @Test
    public void testCreateConnector_ReasoningTemplateSendsSystemPrompt() {
        // Arrange — reasoning_effort selects the alternate request body template
        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("reasoning_effort", "high");
        Connector connector = provider.createConnector("o3", Map.of("openai_api_key", "test_key"), modelParameters);

        // Act
        String payload = buildPayload(connector, "Only answer questions about cooking.");

        // Assert
        assertEquals("high", StringUtils.gson.fromJson(payload, Map.class).get("reasoning_effort"));
        List<Map<String, String>> messages = extractMessages(payload);
        assertEquals("system", messages.get(0).get("role"));
        assertEquals("Only answer questions about cooking.", messages.get(0).get("content"));
    }

    @Test
    public void testCreateConnector_Gpt6LunaAndSolDefaultReasoningEffortToNone() {
        // These models reject function tools in Chat Completions unless reasoning_effort is "none"
        for (String modelId : List.of("gpt-6-luna", "gpt-6-luna-2026-10-01", "gpt-6-sol", "gpt-6-sol-2026-10-01")) {
            Map<String, Object> request = buildToolRequest(modelId, null, Map.of());

            assertEquals(modelId, "none", request.get("reasoning_effort"));
            assertEquals(modelId, 1.0, request.get("temperature"));
            assertFalse(modelId, request.containsKey("top_p"));
            assertEquals(modelId, 1, ((List<?>) request.get("tools")).size());
        }
    }

    @Test
    public void testCreateConnector_Gpt6LunaKeepsTemperatureAndTopP() {
        Map<String, Object> request = buildToolRequest("gpt-6-luna", Map.of("temperature", "0.2", "top_p", "0.9"), Map.of());

        assertEquals("none", request.get("reasoning_effort"));
        assertEquals(0.2, request.get("temperature"));
        assertEquals(0.9, request.get("top_p"));
    }

    @Test
    public void testCreateConnector_Gpt6LunaExecuteTimeParameters() {
        // A temperature given only at execute time is sent; an execute-time effort can't replace the default
        Map<String, Object> request = buildToolRequest("gpt-6-luna", null, Map.of("temperature", "0.7", "reasoning_effort", "high"));

        assertEquals("none", request.get("reasoning_effort"));
        assertEquals(0.7, request.get("temperature"));
    }

    @Test
    public void testCreateConnector_Gpt6LunaExplicitReasoningEffortWins() {
        for (String effort : List.of("none", "high")) {
            Map<String, String> modelParameters = Map.of("reasoning_effort", effort, "temperature", "0.2", "top_p", "0.9");
            Map<String, Object> request = buildToolRequest("gpt-6-luna", modelParameters, Map.of());

            assertEquals(effort, request.get("reasoning_effort"));
            assertFalse(effort, request.containsKey("temperature"));
            assertFalse(effort, request.containsKey("top_p"));
        }
    }

    @Test
    public void testCreateConnector_Gpt6LunaDefaultUsesTheModelThatIsSent() {
        // model_parameters can override the model, and the request carries the overriding value
        Map<String, Object> toLuna = buildToolRequest("gpt-4o", Map.of("model", "gpt-6-luna"), Map.of());
        assertEquals("gpt-6-luna", toLuna.get("model"));
        assertEquals("none", toLuna.get("reasoning_effort"));

        Map<String, Object> fromLuna = buildToolRequest("gpt-6-luna", Map.of("model", "gpt-4o"), Map.of());
        assertEquals("gpt-4o", fromLuna.get("model"));
        assertFalse(fromLuna.containsKey("reasoning_effort"));
    }

    @Test
    public void testCreateConnector_OtherModelsGetNoDefaultReasoningEffort() {
        // Some of these reject reasoning_effort "none", so the default must not reach them
        for (String modelId : List.of("gpt-4o", "gpt-6.2-sol", "gpt-6.1-terra", "gpt-6-luna-mini", "my-gpt-6-luna", "gpt-6-sol-mini")) {
            Map<String, Object> request = buildToolRequest(modelId, null, Map.of());

            assertFalse(modelId, request.containsKey("reasoning_effort"));
            assertEquals(modelId, 1.0, request.get("temperature"));
        }
    }

    /** The request sent for one tool, with executeParameters merged over the connector's own as at execute time. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> buildToolRequest(
        String modelId,
        Map<String, String> modelParameters,
        Map<String, String> executeParameters
    ) {
        Connector connector = provider.createConnector(modelId, Map.of("openai_api_key", "test_key"), modelParameters);
        Map<String, String> params = new HashMap<>(connector.getParameters());
        params.putAll(executeParameters);
        params.put("body", "{\"role\":\"user\",\"content\":\"hi\"}");
        params.put("_tools", "{\"type\":\"function\",\"function\":{\"name\":\"ListIndexTool\"}}");
        params.put("tool_configs", ", \"tools\": [${parameters._tools:-}], \"parallel_tool_calls\": false");
        String payload = connector.createPayload(ConnectorAction.ActionType.PREDICT.name(), params);
        connector.validatePayload(payload);
        return StringUtils.gson.fromJson(payload, Map.class);
    }

    /**
     * Builds the request payload through the connector itself, so the assertions run against what would be
     * sent to the provider. validatePayload is the same gate the remote inference path applies, and it
     * fails on any placeholder the template left unfilled.
     */
    private String buildPayload(Connector connector, String systemPrompt) {
        Map<String, String> params = new HashMap<>(connector.getParameters());
        if (systemPrompt != null) {
            params.put("system_prompt", systemPrompt);
        }
        params.put("body", "{\"role\":\"user\",\"content\":\"hi\"}");
        String payload = connector.createPayload(ConnectorAction.ActionType.PREDICT.name(), params);
        connector.validatePayload(payload);
        assertTrue(StringUtils.isJson(payload));
        return payload;
    }

    private List<Map<String, String>> buildMessages(Connector connector, String systemPrompt) {
        return extractMessages(buildPayload(connector, systemPrompt));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, String>> extractMessages(String payload) {
        return (List<Map<String, String>>) StringUtils.gson.fromJson(payload, Map.class).get("messages");
    }

    @Test
    public void testExtractFinishReason() {
        Map<String, Object> response = Map
            .of("choices", List.of(Map.of("finish_reason", "length", "message", Map.of("role", "assistant"))));
        assertEquals("length", provider.extractFinishReason(response));
    }

    @Test
    public void testChoiceWithoutAMessageStillHasItsFinishReason() {
        Map<String, Object> response = Map.of("choices", List.of(Map.of("index", 0, "finish_reason", "length")));
        assertNull(provider.extractMessageFromResponse(response));
        assertEquals("length", provider.extractFinishReason(response));
    }

    @Test
    public void testExtractFinishReasonMissingIsNull() {
        assertNull(provider.extractFinishReason(null));
        assertNull(provider.extractFinishReason(Map.of()));
        assertNull(provider.extractFinishReason(Map.of("choices", List.of())));
        assertNull(provider.extractFinishReason(Map.of("choices", List.of(Map.of("message", Map.of())))));
    }

    @Test
    public void testRefusalIsReportedAsTheFinishReason() {
        Map<String, Object> message = new HashMap<>();
        message.put("role", "assistant");
        message.put("content", null);
        message.put("refusal", "I can't help with that.");
        Map<String, Object> response = Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", message)));

        assertEquals("refusal", provider.extractFinishReason(response));
        assertTrue(provider.isEmptyReply(response));
    }

    @Test
    public void testIsEmptyReply_NoContentAndNoToolCalls() {
        Map<String, Object> nullContent = new HashMap<>();
        nullContent.put("role", "assistant");
        nullContent.put("content", null);
        for (Map<String, Object> message : List
            .of(
                nullContent,
                Map.<String, Object>of("role", "assistant", "content", ""),
                Map.<String, Object>of("content", List.of(), "tool_calls", List.of())
            )) {
            assertTrue(
                message.toString(),
                provider.isEmptyReply(Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", message))))
            );
        }
    }

    @Test
    public void testIsEmptyReply_FalseForContentOrToolCallsOrAnotherShape() {
        List<Object> parts = List.of(Map.of("type", "text", "text", "hi"));
        List<Object> toolCalls = List.of(Map.of("id", "call_1", "function", Map.of("name", "search", "arguments", "{}")));
        for (Map<String, Object> message : List
            .of(
                Map.<String, Object>of("content", "hi"),
                Map.<String, Object>of("content", parts),
                Map.<String, Object>of("content", "", "tool_calls", toolCalls)
            )) {
            assertFalse(
                message.toString(),
                provider.isEmptyReply(Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", message))))
            );
        }
        assertFalse(provider.isEmptyReply(null));
        assertFalse(provider.isEmptyReply(Map.of("choices", List.of())));
        // No message at all is not the usual shape (e.g. a post-process stripped it), so it's a format error
        assertFalse(provider.isEmptyReply(Map.of("choices", List.of(Map.of("finish_reason", "length")))));
    }

    @Test
    public void testClassifyFinishReason() {
        assertEquals(FinishReasonKind.NORMAL, provider.classifyFinishReason("stop"));
        assertEquals(FinishReasonKind.NORMAL, provider.classifyFinishReason(null));
        assertEquals(FinishReasonKind.TOKEN_LIMIT, provider.classifyFinishReason("length"));
        assertEquals(FinishReasonKind.BLOCKED, provider.classifyFinishReason("content_filter"));
        // A refusal comes from message.refusal, reported as "refusal" by extractFinishReason
        assertEquals(FinishReasonKind.BLOCKED, provider.classifyFinishReason("refusal"));
        assertEquals(FinishReasonKind.UNKNOWN, provider.classifyFinishReason("tool_calls"));
        assertEquals(FinishReasonKind.UNKNOWN, provider.classifyFinishReason("something_new"));
    }

    @Test
    public void testClassifyFinishReasonFallsBackToTheCommonMapping() {
        // OpenAI-compatible servers in front of other models may report those models' reasons
        assertEquals(FinishReasonKind.TOKEN_LIMIT, provider.classifyFinishReason("max_tokens"));
        assertEquals(FinishReasonKind.NORMAL, provider.classifyFinishReason("end_turn"));
    }
}
