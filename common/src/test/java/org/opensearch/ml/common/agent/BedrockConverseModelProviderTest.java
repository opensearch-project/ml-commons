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
import org.opensearch.ml.common.connector.AwsConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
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

public class BedrockConverseModelProviderTest {

    private BedrockConverseModelProvider provider;

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Before
    public void setUp() {
        provider = new BedrockConverseModelProvider();
    }

    @Test
    public void testGetLLMInterface() {
        // Act
        String result = provider.getLLMInterface();

        // Assert
        assertEquals("bedrock/converse/claude", result);
    }

    @Test
    public void testCreateConnector_WithFullParameters() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-west-2");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert
        assertNotNull(connector);
        assertTrue(connector instanceof AwsConnector);
        AwsConnector awsConnector = (AwsConnector) connector;
        assertEquals("Auto-generated Bedrock Converse connector for Agent", awsConnector.getName());
        assertEquals("Auto-generated connector for Bedrock Converse API", awsConnector.getDescription());
        assertEquals("aws_sigv4", awsConnector.getProtocol());
        assertEquals("us-west-2", awsConnector.getParameters().get("region"));
        assertEquals("bedrock", awsConnector.getParameters().get("service_name"));
        assertEquals(modelId, awsConnector.getParameters().get("model"));
        assertNotNull(awsConnector.getActions());
        assertEquals(1, awsConnector.getActions().size());
        // Verify request body template contains inferenceConfig
        String requestBody = awsConnector.getActions().get(0).getRequestBody();
        assertTrue(requestBody.contains("inferenceConfig"));
        assertTrue(requestBody.contains("${parameters.max_tokens:-4096}"));
        assertTrue(requestBody.contains("${parameters.temperature_field:-}"));
        // Verify temperature_field is set as a connector parameter (default when no top_p)
        assertEquals(", \"temperature\": 1.0", awsConnector.getParameters().get("temperature_field"));
    }

    @Test
    public void testCreateConnector_WithTemperature_SubstitutesToValidJson() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-west-2");
        modelParameters.put("max_tokens", "10");
        modelParameters.put("temperature", "0.5");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert — perform actual template substitution like production code does
        AwsConnector awsConnector = (AwsConnector) connector;
        String requestBody = awsConnector.getActions().get(0).getRequestBody();
        Map<String, String> params = new HashMap<>(awsConnector.getParameters());
        params.put("system_prompt", "You are helpful.");
        params.put("body", "{\"role\":\"user\",\"content\":[{\"text\":\"hi\"}]}");
        org.apache.commons.text.StringSubstitutor sub = new org.apache.commons.text.StringSubstitutor(params, "${parameters.", "}");
        sub.setEnableUndefinedVariableException(false);
        String resolved = sub.replace(requestBody);

        // Parse and verify inferenceConfig
        assertTrue(resolved.contains("\"inferenceConfig\""));
        assertTrue(resolved.contains("\"maxTokens\": 10"));
        assertTrue(resolved.contains("\"temperature\": 0.5"));
        assertFalse(resolved.contains("topP"));
    }

    @Test
    public void testCreateConnector_WithTopPOnly_SubstitutesToValidJson() {
        // Arrange — top_p without temperature (mutex behavior)
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-west-2");
        modelParameters.put("max_tokens", "50");
        modelParameters.put("top_p", "0.9");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert
        AwsConnector awsConnector = (AwsConnector) connector;
        assertNotNull(awsConnector.getParameters().get("top_p_field"));
        assertNull(awsConnector.getParameters().get("temperature_field"));

        // Perform substitution and verify temperature is NOT present (mutex)
        String requestBody = awsConnector.getActions().get(0).getRequestBody();
        Map<String, String> params = new HashMap<>(awsConnector.getParameters());
        params.put("system_prompt", "You are helpful.");
        params.put("body", "{\"role\":\"user\",\"content\":[{\"text\":\"hi\"}]}");
        org.apache.commons.text.StringSubstitutor sub = new org.apache.commons.text.StringSubstitutor(params, "${parameters.", "}");
        sub.setEnableUndefinedVariableException(false);
        String resolved = sub.replace(requestBody);

        assertTrue(resolved.contains("\"maxTokens\": 50"));
        assertTrue(resolved.contains("\"topP\": 0.9"));
        assertFalse(resolved.contains("\"temperature\""));
    }

    @Test
    public void testCreateConnector_WithBothTopPAndTemperature_TopPWins() {
        // Arrange — when both are provided, top_p takes priority, temperature is dropped
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-west-2");
        modelParameters.put("max_tokens", "10");
        modelParameters.put("temperature", "0.5");
        modelParameters.put("top_p", "0.9");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert — temperature_field should NOT be set (top_p overrides)
        AwsConnector awsConnector = (AwsConnector) connector;
        assertNotNull(awsConnector.getParameters().get("top_p_field"));
        assertNull(awsConnector.getParameters().get("temperature_field"));

        // Verify resolved JSON has topP but not temperature
        String requestBody = awsConnector.getActions().get(0).getRequestBody();
        Map<String, String> params = new HashMap<>(awsConnector.getParameters());
        params.put("system_prompt", "You are helpful.");
        params.put("body", "{\"role\":\"user\",\"content\":[{\"text\":\"hi\"}]}");
        org.apache.commons.text.StringSubstitutor sub = new org.apache.commons.text.StringSubstitutor(params, "${parameters.", "}");
        sub.setEnableUndefinedVariableException(false);
        String resolved = sub.replace(requestBody);

        assertTrue(resolved.contains("\"topP\": 0.9"));
        assertFalse(resolved.contains("\"temperature\""));
    }

    @Test
    public void testCreateConnector_WithoutTopP_NoTopPField() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-west-2");
        modelParameters.put("max_tokens", "100");

        // Act
        Connector connector = provider.createConnector(modelId, credential, modelParameters);

        // Assert
        AwsConnector awsConnector = (AwsConnector) connector;
        assertNull(awsConnector.getParameters().get("top_p_field"));
        // temperature_field should be set with default
        assertEquals(", \"temperature\": 1.0", awsConnector.getParameters().get("temperature_field"));
    }

    @Test
    public void testCreateConnector_InvalidNumericParameter_ThrowsException() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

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
    public void testCreateConnector_WithDefaultRegion() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_key");
        credential.put("secret_key", "test_secret");

        // Act
        Connector connector = provider.createConnector(modelId, credential, null);

        // Assert
        assertNotNull(connector);
        assertTrue(connector instanceof AwsConnector);
        AwsConnector awsConnector = (AwsConnector) connector;
        assertEquals("us-east-1", awsConnector.getParameters().get("region"));
    }

    @Test
    public void testCreateConnector_WithNullCredential() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "eu-west-1");

        // Arrange & Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");
        // Act
        provider.createConnector(modelId, null, modelParameters);
    }

    @Test
    public void testCreateConnector_WithEmptyCredential() {
        // Arrange
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "ap-southeast-1");

        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");

        // Act
        provider.createConnector(modelId, credential, modelParameters);
    }

    @Test
    public void testCreateModelInput() {
        // Arrange
        String modelName = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";

        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");
        provider.createConnector(modelName, new HashMap<>(), new HashMap<>());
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
        assertTrue(body.contains("\"text\":\"Hello, how are you?\""));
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
        assertTrue(body.contains("\"image\""));
        assertTrue(body.contains("\"format\":\"png\""));
        assertTrue(body.contains("\"bytes\""));
        assertTrue(body.contains("base64encodeddata"));
    }

    @Test
    public void testMapContentBlocks_ImageWithS3URL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.URL, "jpeg", "s3://bucket/image.jpg");
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("s3Location"));
        assertTrue(body.contains("s3:") && body.contains("bucket") && body.contains("image.jpg"));
    }

    @Test
    public void testMapContentBlocks_ImageWithInvalidURL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.URL, "jpeg", "https://example.com/image.jpg");
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for non-S3 URL");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("URL-based content must use S3 URIs"));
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

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"document\""));
        assertTrue(body.contains("\"format\":\"pdf\""));
        assertTrue(body.contains("\"bytes\""));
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

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"video\""));
        assertTrue(body.contains("\"format\":\"mp4\""));
        assertTrue(body.contains("\"bytes\""));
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
        assertTrue(body.contains("\"image\""));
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
        String modelId = "us.anthropic.claude-3-5-sonnet-20241022-v2:0";
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_key");
        credential.put("secret_key", "test_secret");

        // Act
        Connector connector = provider.createConnector(modelId, credential, null);

        // Assert
        assertTrue(connector instanceof AwsConnector);
        AwsConnector awsConnector = (AwsConnector) connector;
        assertNotNull(awsConnector.getConnectorClientConfig());
        assertEquals(Integer.valueOf(3), awsConnector.getConnectorClientConfig().getMaxRetryTimes());
    }

    @Test
    public void testMapContentBlocks_VideoWithS3URL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock videoBlock = new ContentBlock();
        videoBlock.setType(ContentType.VIDEO);
        VideoContent video = new VideoContent(SourceType.URL, "mp4", "s3://bucket/video.mp4");
        videoBlock.setVideo(video);
        blocks.add(videoBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("s3Location"));
        assertTrue(body.contains("s3:") && body.contains("bucket") && body.contains("video.mp4"));
    }

    @Test
    public void testMapContentBlocks_DocumentWithS3URL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock docBlock = new ContentBlock();
        docBlock.setType(ContentType.DOCUMENT);
        DocumentContent doc = new DocumentContent(SourceType.URL, "pdf", "s3://bucket/document.pdf");
        docBlock.setDocument(doc);
        blocks.add(docBlock);

        // Act
        Map<String, String> result = provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("s3Location"));
        assertTrue(body.contains("s3:") && body.contains("bucket") && body.contains("document.pdf"));
    }

    @Test
    public void testMapContentBlocks_VideoWithInvalidURL() {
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
            fail("Should throw IllegalArgumentException for non-S3 URL");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("URL-based content must use S3 URIs"));
        }
    }

    @Test
    public void testMapContentBlocks_DocumentWithInvalidURL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock docBlock = new ContentBlock();
        docBlock.setType(ContentType.DOCUMENT);
        DocumentContent doc = new DocumentContent(SourceType.URL, "pdf", "http://example.com/doc.pdf");
        docBlock.setDocument(doc);
        blocks.add(docBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for non-S3 URL");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("URL-based content must use S3 URIs"));
        }
    }

    @Test
    public void testMapContentBlocks_ImageWithNullURL() {
        // Arrange
        List<ContentBlock> blocks = new ArrayList<>();
        ContentBlock imageBlock = new ContentBlock();
        imageBlock.setType(ContentType.IMAGE);
        ImageContent image = new ImageContent(SourceType.URL, "jpeg", null);
        imageBlock.setImage(image);
        blocks.add(imageBlock);

        // Act & Assert
        try {
            provider.mapContentBlocks(blocks, MLAgentType.CONVERSATIONAL);
            fail("Should throw IllegalArgumentException for null URL");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("URL-based content must use S3 URIs"));
        }
    }

    // Tests for mapAgentInput method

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
        assertTrue(body.contains("\"text\":\"Hello, how are you?\""));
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
        assertTrue(body.contains("\"image\""));
        assertTrue(body.contains("\"format\":\"png\""));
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

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"video\""));
        assertTrue(body.contains("\"format\":\"mp4\""));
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

        // Act
        Map<String, String> result = provider.mapAgentInput(agentInput, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("\"document\""));
        assertTrue(body.contains("\"format\":\"pdf\""));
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
    public void testMapMessages_WithAssistantToolCalls() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // User message
        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What's the weather?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        // Assistant message with tool calls
        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("Let me check the weather");
        assistantContent.add(assistantBlock);

        Message assistantMsg = new Message("assistant", assistantContent);
        List<ToolCall> toolCalls = new ArrayList<>();
        ToolCall.ToolFunction function = new ToolCall.ToolFunction("get_weather", "{\"location\":\"NYC\"}");
        ToolCall toolCall = new ToolCall("call-123", "function", function);
        toolCalls.add(toolCall);
        assistantMsg.setToolCalls(toolCalls);
        messages.add(assistantMsg);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("toolUse"));
        assertTrue(body.contains("call-123"));
        assertTrue(body.contains("get_weather"));
    }

    @Test
    public void testMapMessages_WithToolResultMessages() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // User message
        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What's the weather?");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        // Tool result message
        List<ContentBlock> toolContent = new ArrayList<>();
        ContentBlock toolBlock = new ContentBlock();
        toolBlock.setType(ContentType.TEXT);
        toolBlock.setText("72F and sunny");
        toolContent.add(toolBlock);

        Message toolMsg = new Message("tool", toolContent);
        toolMsg.setToolCallId("call-123");
        messages.add(toolMsg);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        assertTrue(body.contains("toolResult"));
        assertTrue(body.contains("call-123"));
        assertTrue(body.contains("72F and sunny"));
        // Tool role should be converted to user
        assertTrue(body.contains("\"role\":\"user\""));
    }

    @Test
    public void testMapMessages_WithMultipleConsecutiveToolResults() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // User message
        List<ContentBlock> userContent = new ArrayList<>();
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("Get weather and time");
        userContent.add(userBlock);
        messages.add(new Message("user", userContent));

        // First tool result
        List<ContentBlock> tool1Content = new ArrayList<>();
        ContentBlock tool1Block = new ContentBlock();
        tool1Block.setType(ContentType.TEXT);
        tool1Block.setText("72F and sunny");
        tool1Content.add(tool1Block);
        Message toolMsg1 = new Message("tool", tool1Content);
        toolMsg1.setToolCallId("call-1");
        messages.add(toolMsg1);

        // Second tool result
        List<ContentBlock> tool2Content = new ArrayList<>();
        ContentBlock tool2Block = new ContentBlock();
        tool2Block.setType(ContentType.TEXT);
        tool2Block.setText("3:00 PM");
        tool2Content.add(tool2Block);
        Message toolMsg2 = new Message("tool", tool2Content);
        toolMsg2.setToolCallId("call-2");
        messages.add(toolMsg2);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        // Both tool results should be in the same user message
        assertTrue(body.contains("call-1"));
        assertTrue(body.contains("call-2"));
        assertTrue(body.contains("72F and sunny"));
        assertTrue(body.contains("3:00 PM"));
    }

    @Test
    public void testMapMessages_WithAssistantToolCallsAndContent() {
        // Arrange
        List<Message> messages = new ArrayList<>();

        // Assistant message with both content and tool calls
        List<ContentBlock> assistantContent = new ArrayList<>();
        ContentBlock assistantBlock = new ContentBlock();
        assistantBlock.setType(ContentType.TEXT);
        assistantBlock.setText("I'll check that for you");
        assistantContent.add(assistantBlock);

        Message assistantMsg = new Message("assistant", assistantContent);
        List<ToolCall> toolCalls = new ArrayList<>();
        ToolCall.ToolFunction function = new ToolCall.ToolFunction("search", "{}");
        ToolCall toolCall = new ToolCall("call-456", "function", function);
        toolCalls.add(toolCall);
        assistantMsg.setToolCalls(toolCalls);
        messages.add(assistantMsg);

        // Act
        Map<String, String> result = provider.mapMessages(messages, MLAgentType.CONVERSATIONAL);

        // Assert
        assertNotNull(result);
        assertTrue(result.containsKey("body"));
        String body = result.get("body");
        // Should contain both text content and toolUse
        assertTrue(body.contains("I'll check that for you"));
        assertTrue(body.contains("toolUse"));
        assertTrue(body.contains("search"));
    }

    // ==================== Tests for parseToUnifiedMessage ====================

    @Test
    public void testParseResponseMessage_TextContent() {
        String json = "{\"role\":\"assistant\",\"content\":[{\"text\":\"Hello world\"}]}";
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
    public void testParseResponseMessage_ToolUse() {
        String json =
            "{\"role\":\"assistant\",\"content\":[{\"toolUse\":{\"toolUseId\":\"tc_1\",\"name\":\"search\",\"input\":{\"query\":\"test\"}}}]}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals("assistant", result.getRole());
        assertNull(result.getContent()); // no text blocks
        assertNotNull(result.getToolCalls());
        assertEquals(1, result.getToolCalls().size());
        assertEquals("tc_1", result.getToolCalls().get(0).getId());
        assertEquals("search", result.getToolCalls().get(0).getFunction().getName());
        assertTrue(result.getToolCalls().get(0).getFunction().getArguments().contains("test"));
    }

    @Test
    public void testParseResponseMessage_TextAndToolUse() {
        String json = "{\"role\":\"assistant\",\"content\":["
            + "{\"text\":\"Let me search\"},"
            + "{\"toolUse\":{\"toolUseId\":\"tc_2\",\"name\":\"lookup\",\"input\":{}}}"
            + "]}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals(1, result.getContent().size());
        assertEquals("Let me search", result.getContent().get(0).getText());
        assertEquals(1, result.getToolCalls().size());
        assertEquals("lookup", result.getToolCalls().get(0).getFunction().getName());
    }

    @Test
    public void testParseResponseMessage_ToolResult() {
        String json =
            "{\"role\":\"user\",\"content\":[{\"toolResult\":{\"toolUseId\":\"tc_1\",\"content\":[{\"text\":\"Result data\"}]}}]}";
        Message result = provider.parseToUnifiedMessage(json);

        assertNotNull(result);
        assertEquals("tool", result.getRole()); // Bedrock user+toolResult mapped to "tool"
        assertEquals("tc_1", result.getToolCallId());
        assertEquals(1, result.getContent().size());
        assertEquals("Result data", result.getContent().get(0).getText());
    }

    @Test
    public void testParseResponseMessage_NullJson() {
        // fromJson throws on null
        try {
            provider.parseToUnifiedMessage(null);
            fail("Expected exception");
        } catch (IllegalArgumentException e) {
            // expected
        }
    }

    @Test
    public void testParseResponseMessage_EmptyContent() {
        String json = "{\"role\":\"assistant\",\"content\":[]}";
        Message result = provider.parseToUnifiedMessage(json);
        assertNull(result);
    }

    @Test
    public void testParseResponseMessage_NoTextOrTools() {
        // Content with only unknown keys
        String json = "{\"role\":\"assistant\",\"content\":[{\"unknown\":\"value\"}]}";
        Message result = provider.parseToUnifiedMessage(json);
        assertNull(result);
    }

    // ==================== Tests for extractMessageFromResponse ====================

    @Test
    public void testExtractMessageFromResponse_ValidBedrockResponse() {
        // Arrange
        Map<String, Object> message = new HashMap<>();
        message.put("role", "assistant");
        List<Map<String, String>> content = new ArrayList<>();
        Map<String, String> textBlock = new HashMap<>();
        textBlock.put("text", "Hello world");
        content.add(textBlock);
        message.put("content", content);

        Map<String, Object> output = new HashMap<>();
        output.put("message", message);

        Map<String, Object> responseData = new HashMap<>();
        responseData.put("output", output);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNotNull(result);
        assertTrue(result.contains("\"role\":\"assistant\""));
        assertTrue(result.contains("\"content\""));
        assertTrue(result.contains("Hello world"));
    }

    @Test
    public void testExtractMessageFromResponse_NullResponseData() {
        // Act
        String result = provider.extractMessageFromResponse(null);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_MissingOutput() {
        // Arrange
        Map<String, Object> responseData = new HashMap<>();

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_MissingMessage() {
        // Arrange
        Map<String, Object> output = new HashMap<>();
        Map<String, Object> responseData = new HashMap<>();
        responseData.put("output", output);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_OutputNotMap() {
        // Arrange
        Map<String, Object> responseData = new HashMap<>();
        responseData.put("output", "not a map");

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNull(result);
    }

    @Test
    public void testExtractMessageFromResponse_WithToolUse() {
        // Arrange
        Map<String, Object> message = new HashMap<>();
        message.put("role", "assistant");
        List<Map<String, Object>> content = new ArrayList<>();
        Map<String, Object> toolUse = new HashMap<>();
        Map<String, Object> toolUseData = new HashMap<>();
        toolUseData.put("toolUseId", "tc_1");
        toolUseData.put("name", "search");
        toolUseData.put("input", Map.of("query", "test"));
        toolUse.put("toolUse", toolUseData);
        content.add(toolUse);
        message.put("content", content);

        Map<String, Object> output = new HashMap<>();
        output.put("message", message);

        Map<String, Object> responseData = new HashMap<>();
        responseData.put("output", output);

        // Act
        String result = provider.extractMessageFromResponse(responseData);

        // Assert
        assertNotNull(result);
        assertTrue(result.contains("\"role\":\"assistant\""));
        assertTrue(result.contains("toolUse"));
    }

    @Test
    public void testCreateConnector_SystemPromptDefaultsWhenNotSet() {
        // Arrange — a direct _predict against the auto-created model runs without an agent runner and so
        // never sets system_prompt
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");
        Connector connector = provider.createConnector("anthropic.claude-v2", credential, new HashMap<>());

        // Act — validatePayload is the gate that rejects a placeholder the template left unfilled
        Map<String, String> params = new HashMap<>(connector.getParameters());
        params.put("body", "{\"role\":\"user\",\"content\":[{\"text\":\"hi\"}]}");
        String payload = connector.createPayload(ConnectorAction.ActionType.PREDICT.name(), params);
        connector.validatePayload(payload);

        // Assert
        assertTrue(StringUtils.isJson(payload));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> system = (List<Map<String, Object>>) StringUtils.gson.fromJson(payload, Map.class).get("system");
        assertEquals("You are a helpful assistant", system.get(0).get("text"));
    }

    @Test
    public void testExtractFinishReason() {
        assertEquals("max_tokens", provider.extractFinishReason(Map.of("stopReason", "max_tokens", "output", Map.of())));
    }

    @Test
    public void testExtractFinishReasonMissingIsNull() {
        assertNull(provider.extractFinishReason(null));
        assertNull(provider.extractFinishReason(Map.of("output", Map.of())));
    }

    @Test
    public void testIsEmptyReply_NoContentOrOnlyReasoning() {
        Map<String, Object> reasoning = Map.of("reasoningContent", Map.of("reasoningText", Map.of("text", "thinking...")));
        for (Object content : List.of(List.of(), List.of(reasoning))) {
            Map<String, Object> response = Map
                .of("stopReason", "max_tokens", "output", Map.of("message", Map.of("role", "assistant", "content", content)));
            assertTrue(content.toString(), provider.isEmptyReply(response));
        }
        assertTrue(provider.isEmptyReply(Map.of("output", Map.of("message", Map.of("role", "assistant")))));
    }

    @Test
    public void testIsEmptyReply_FalseForAnswerBlocksOrAMissingMessage() {
        List<Object> toolUse = List.of(Map.of("toolUse", Map.of("toolUseId", "t1", "name", "search", "input", Map.of())));
        List<Object> unknownBlock = List.of(Map.of("citationsContent", Map.of()));
        for (Object content : List.of(List.of(Map.of("text", "hi")), toolUse, unknownBlock)) {
            Map<String, Object> response = Map.of("stopReason", "end_turn", "output", Map.of("message", Map.of("content", content)));
            assertFalse(content.toString(), provider.isEmptyReply(response));
        }
        assertFalse(provider.isEmptyReply(null));
        // A missing output.message is not the usual shape (e.g. a post-process stripped it), so it's a format error
        assertFalse(provider.isEmptyReply(Map.of("stopReason", "end_turn", "output", Map.of())));
    }

    @Test
    public void testClassifyFinishReason() {
        assertEquals(FinishReasonKind.NORMAL, provider.classifyFinishReason("end_turn"));
        assertEquals(FinishReasonKind.NORMAL, provider.classifyFinishReason("stop_sequence"));
        assertEquals(FinishReasonKind.NORMAL, provider.classifyFinishReason(null));
        assertEquals(FinishReasonKind.TOKEN_LIMIT, provider.classifyFinishReason("max_tokens"));
        assertEquals(FinishReasonKind.CONTEXT_WINDOW, provider.classifyFinishReason("model_context_window_exceeded"));
        assertEquals(FinishReasonKind.BLOCKED, provider.classifyFinishReason("guardrail_intervened"));
        assertEquals(FinishReasonKind.BLOCKED, provider.classifyFinishReason("content_filtered"));
        assertEquals(FinishReasonKind.MALFORMED, provider.classifyFinishReason("malformed_model_output"));
        assertEquals(FinishReasonKind.MALFORMED, provider.classifyFinishReason("malformed_tool_use"));
        assertEquals(FinishReasonKind.UNKNOWN, provider.classifyFinishReason("tool_use"));
        assertEquals(FinishReasonKind.UNKNOWN, provider.classifyFinishReason("something_new"));
    }
}
