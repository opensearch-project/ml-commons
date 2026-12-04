/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.agent;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorClientConfig;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.input.execute.agent.ModelProviderType;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;

public class AgentModelServiceTest {

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Test
    public void testCreateModelFromSpec_Success() {
        // Arrange
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_access_key");
        credential.put("secret_key", "test_secret_key");

        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-west-2");

        MLAgentModelSpec modelSpec = MLAgentModelSpec
            .builder()
            .modelId("us.anthropic.claude-3-5-sonnet-20241022-v2:0")
            .modelProvider("bedrock/converse")
            .credential(credential)
            .modelParameters(modelParameters)
            .build();

        // Act
        MLRegisterModelInput result = AgentModelService.createModelFromSpec(modelSpec);

        // Assert
        assertNotNull(result);
        assertNotNull(result.getConnector());
        assertFalse(result.isDeployModel());
        // No model_config: the remote text-embedding checks (space_type etc.) do not apply to agent-created models.
        assertNull(result.getModelConfig());
    }

    @Test
    public void testCreateModelFromSpec_NullModelSpec() {
        // Arrange & Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Model specification not found");

        // Act
        AgentModelService.createModelFromSpec(null);
    }

    @Test
    public void testCreateModelFromSpec_EmptyModelId() {
        // Arrange
        MLAgentModelSpec modelSpec = MLAgentModelSpec.builder().modelId("   ").modelProvider("bedrock/converse").build();

        // Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("model_id cannot be null or empty");

        // Act
        AgentModelService.createModelFromSpec(modelSpec);
    }

    @Test
    public void testCreateModelFromSpec_EmptyModelProvider() {
        // Arrange
        MLAgentModelSpec modelSpec = MLAgentModelSpec.builder().modelId("test-model-id").modelProvider("  ").build();

        // Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("model_provider cannot be null or empty");

        // Act
        AgentModelService.createModelFromSpec(modelSpec);
    }

    @Test
    public void testCreateModelFromSpec_UnsupportedModelProvider() {
        // Arrange
        MLAgentModelSpec modelSpec = MLAgentModelSpec.builder().modelId("test-model-id").modelProvider("unsupported/provider").build();

        // Build expected message dynamically from enum
        String supportedTypes = Stream.of(ModelProviderType.values()).map(ModelProviderType::getValue).collect(Collectors.joining(", "));
        String expectedMessage = "Unknown model provider type. Supported types: " + supportedTypes;

        // Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage(expectedMessage);

        // Act
        AgentModelService.createModelFromSpec(modelSpec);
    }

    @Test
    public void testCreateModelFromSpec_WithoutCredential() {
        // Arrange
        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "us-east-1");

        MLAgentModelSpec modelSpec = MLAgentModelSpec
            .builder()
            .modelId("us.anthropic.claude-3-5-sonnet-20241022-v2:0")
            .modelProvider("bedrock/converse")
            .credential(null)
            .modelParameters(modelParameters)
            .build();

        // Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");

        AgentModelService.createModelFromSpec(modelSpec);
    }

    @Test
    public void testCreateModelFromSpec_WithoutModelParameters() {
        // Arrange
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_key");
        credential.put("secret_key", "test_secret");

        MLAgentModelSpec modelSpec = MLAgentModelSpec
            .builder()
            .modelId("us.anthropic.claude-3-5-sonnet-20241022-v2:0")
            .modelProvider("bedrock/converse")
            .credential(credential)
            .modelParameters(null)
            .build();

        // Act
        MLRegisterModelInput result = AgentModelService.createModelFromSpec(modelSpec);

        // Assert
        assertNotNull(result);
        assertNotNull(result.getConnector());
    }

    @Test
    public void testCreateModelFromSpec_MinimalConfiguration() {
        // Arrange - Test with only required fields
        MLAgentModelSpec modelSpec = MLAgentModelSpec
            .builder()
            .modelId("us.anthropic.claude-3-5-sonnet-20241022-v2:0")
            .modelProvider("bedrock/converse")
            .build();

        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");

        // Act
        AgentModelService.createModelFromSpec(modelSpec);
    }

    @Test
    public void testInferLLMInterface_Success() {
        // Act
        String result = AgentModelService.inferLLMInterface("bedrock/converse");

        // Assert
        assertNotNull(result);
        assertEquals("bedrock/converse/claude", result);
    }

    @Test
    public void testInferLLMInterface_NullProvider() {
        // Act
        String result = AgentModelService.inferLLMInterface(null);

        // Assert
        assertNull(result);
    }

    @Test
    public void testInferLLMInterface_UnsupportedProvider() {
        // Act
        String result = AgentModelService.inferLLMInterface("unsupported/provider");

        // Assert
        assertNull(result);
    }

    @Test
    public void testInferLLMInterface_EmptyProvider() {
        // Act
        String result = AgentModelService.inferLLMInterface("");

        // Assert
        assertNull(result);
    }

    @Test
    public void testInferLLMInterface_InvalidProvider() {
        // Act
        String result = AgentModelService.inferLLMInterface("invalid-provider");

        // Assert
        assertNull(result);
    }

    @Test
    public void testCreateModelFromSpec_WithEmptyCredentialMap() {
        // Arrange
        Map<String, String> credential = new HashMap<>();
        Map<String, String> modelParameters = new HashMap<>();
        modelParameters.put("region", "eu-west-1");

        MLAgentModelSpec modelSpec = MLAgentModelSpec
            .builder()
            .modelId("us.anthropic.claude-3-5-sonnet-20241022-v2:0")
            .modelProvider("bedrock/converse")
            .credential(credential)
            .modelParameters(modelParameters)
            .build();

        // Assert
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing credential");

        // Act
        AgentModelService.createModelFromSpec(modelSpec);
    }

    @Test
    public void testCreateModelFromSpec_WithEmptyModelParametersMap() {
        // Arrange
        Map<String, String> credential = new HashMap<>();
        credential.put("access_key", "test_key");
        credential.put("secret_key", "test_secret");
        Map<String, String> modelParameters = new HashMap<>();

        MLAgentModelSpec modelSpec = MLAgentModelSpec
            .builder()
            .modelId("us.anthropic.claude-3-5-sonnet-20241022-v2:0")
            .modelProvider("bedrock/converse")
            .credential(credential)
            .modelParameters(modelParameters)
            .build();

        // Act
        MLRegisterModelInput result = AgentModelService.createModelFromSpec(modelSpec);

        // Assert
        assertNotNull(result);
        assertNotNull(result.getConnector());
    }

    private static MLAgentModelSpec specWith(String provider, ConnectorClientConfig clientConfig) {
        return MLAgentModelSpec
            .builder()
            .modelId("some-model")
            .modelProvider(provider)
            .credential(Map.of("openai_api_key", "k", "access_key", "a", "secret_key", "s", "gemini_api_key", "g"))
            .modelParameters(Map.of("region", "us-east-1"))
            .clientConfig(clientConfig)
            .build();
    }

    @Test
    public void testClientConfigOverridesOnlyTheFieldsSet() {
        for (ModelProviderType provider : ModelProviderType.values()) {
            MLRegisterModelInput input = AgentModelService
                .createModelFromSpec(specWith(provider.getValue(), ConnectorClientConfig.builder().readTimeout(120).build()));
            ConnectorClientConfig config = input.getConnector().getConnectorClientConfig();
            assertEquals(provider.getValue(), Integer.valueOf(120), config.getReadTimeout());
            // Everything else keeps the provider's defaults, including the agents' 3 retries.
            assertEquals(provider.getValue(), Integer.valueOf(3), config.getMaxRetryTimes());
            assertEquals(provider.getValue(), ConnectorClientConfig.CONNECTION_TIMEOUT_DEFAULT_VALUE, config.getConnectionTimeout());
        }
    }

    @Test
    public void testWithoutClientConfigTheProviderDefaultsAreUnchanged() {
        ConnectorClientConfig config = AgentModelService
            .createModelFromSpec(specWith("openai/v1/chat/completions", null))
            .getConnector()
            .getConnectorClientConfig();
        assertEquals(ConnectorClientConfig.READ_TIMEOUT_DEFAULT_VALUE, config.getReadTimeout());
        assertEquals(Integer.valueOf(3), config.getMaxRetryTimes());
    }

    @Test
    public void testClientConfigCanOverrideRetries() {
        ConnectorClientConfig config = AgentModelService
            .createModelFromSpec(
                specWith("openai/v1/chat/completions", ConnectorClientConfig.builder().maxRetryTimes(0).connectionTimeout(5).build())
            )
            .getConnector()
            .getConnectorClientConfig();
        assertEquals(Integer.valueOf(0), config.getMaxRetryTimes());
        assertEquals(Integer.valueOf(5), config.getConnectionTimeout());
        assertEquals(ConnectorClientConfig.READ_TIMEOUT_DEFAULT_VALUE, config.getReadTimeout());
    }

    @Test
    public void testApplyClientConfigOverridesToleratesNulls() {
        AgentModelService.applyClientConfigOverrides(null, ConnectorClientConfig.builder().readTimeout(1).build());
        ConnectorClientConfig target = new ConnectorClientConfig();
        AgentModelService.applyClientConfigOverrides(target, null);
        assertEquals(new ConnectorClientConfig(), target);
    }

    @Test
    public void testClientConfigIsKeptWhenTheConnectorHasNone() {
        // A provider connector created without a client config must not drop the agent's overrides.
        Connector connector = HttpConnector.builder().name("c").protocol(ConnectorProtocols.HTTP).build();
        assertNull(connector.getConnectorClientConfig());

        AgentModelService.applyClientConfig(connector, ConnectorClientConfig.builder().readTimeout(120).build());

        ConnectorClientConfig config = connector.getConnectorClientConfig();
        assertEquals(Integer.valueOf(120), config.getReadTimeout());
        assertEquals(ConnectorClientConfig.CONNECTION_TIMEOUT_DEFAULT_VALUE, config.getConnectionTimeout());
        assertEquals(ConnectorClientConfig.MAX_RETRY_TIMES_DEFAULT_VALUE, config.getMaxRetryTimes());
    }

    @Test
    public void testNoClientConfigLeavesTheConnectorUnchanged() {
        Connector connector = HttpConnector.builder().name("c").protocol(ConnectorProtocols.HTTP).build();

        AgentModelService.applyClientConfig(connector, null);

        assertNull(connector.getConnectorClientConfig());
    }
}
