/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.agent;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionRequest;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.ml.common.agent.LLMSpec;
import org.opensearch.ml.common.agent.MLAgent;
import org.opensearch.ml.common.agent.MLAgentModelSpec;
import org.opensearch.ml.common.agent.MLToolSpec;
import org.opensearch.ml.common.agent.TokenUsage;
import org.opensearch.ml.common.input.execute.agent.ContentBlock;
import org.opensearch.ml.common.input.execute.agent.ContentType;
import org.opensearch.ml.common.input.execute.agent.Message;
import org.opensearch.ml.common.memory.Memory;
import org.opensearch.ml.common.model.FinishReasonKind;
import org.opensearch.ml.common.model.ModelProvider;
import org.opensearch.ml.common.output.model.ModelTensor;
import org.opensearch.ml.common.output.model.ModelTensorOutput;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskAction;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.function_calling.FunctionCalling;
import org.opensearch.ml.engine.function_calling.LLMMessage;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.transport.client.Client;

public class MLChatAgentRunnerV2Test {

    @Mock
    private Client client;
    private Settings settings;
    @Mock
    private ClusterService clusterService;
    @Mock
    private NamedXContentRegistry xContentRegistry;
    @Mock
    private Map<String, Tool.Factory> toolFactories;
    @Mock
    private SdkClient sdkClient;
    @Mock
    private Encryptor encryptor;
    @Mock
    private Memory memory;
    @Mock
    private MLAgent mlAgent;
    @Mock
    private LLMSpec llmSpec;
    @Mock
    private ModelProvider modelProvider;
    @Mock
    private FunctionCalling functionCalling;
    @Mock
    private Tool.Factory toolFactory;
    @Mock
    private Tool tool;

    private MLChatAgentRunnerV2 runner;

    @Before
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        // parseToUnifiedMessages is concrete: let it delegate to the stubbed parseToUnifiedMessage, as in production.
        when(modelProvider.parseToUnifiedMessages(anyString())).thenCallRealMethod();
        settings = Settings.builder().build();
        // Real cluster settings, empty so tool search is off.
        when(clusterService.getClusterSettings())
            .thenReturn(
                new ClusterSettings(
                    settings,
                    Set
                        .of(
                            MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_ENABLED,
                            MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_EMBEDDING_MODEL_ID,
                            MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT
                        )
                )
            );
        runner = new MLChatAgentRunnerV2(client, settings, clusterService, xContentRegistry, toolFactories, sdkClient, encryptor);

        // Setup basic agent configuration
        when(mlAgent.getType()).thenReturn("conversational_v2");
        when(mlAgent.getLlm()).thenReturn(llmSpec);
        when(llmSpec.getModelId()).thenReturn("test-model-id");
        when(mlAgent.getTenantId()).thenReturn("test-tenant");

        MLAgentModelSpec modelSpec = new MLAgentModelSpec("model-123", "bedrock", null, null);
        when(mlAgent.getModel()).thenReturn(modelSpec);
    }

    // ==================== Tests for getDefaultMaxIterations ====================

    @Test
    public void testGetDefaultMaxIterations() {
        // Act
        int result = runner.getDefaultMaxIterations();

        // Assert
        assertEquals(5, result);
    }

    // ==================== Tests for executeAgentLogic (ReAct loop) ====================

    @Test
    public void testExecuteAgentLogic_NoToolCalls_EndTurn() {
        // Arrange
        Map<String, String> params = new HashMap<>();
        params.put("agent_id", "test-agent");

        List<Message> conversationHistory = createConversationHistory();

        // Mock LLM response with no tool calls (end_turn)
        mockLLMResponseWithNoTools();

        // Mock ModelProvider
        when(modelProvider.mapMessages(anyList(), any())).thenReturn(Map.of("body", "test body"));

        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        // Act
        runner.executeAgentLogic(mlAgent, params, conversationHistory, functionCalling, modelProvider, listener);

        // Assert
        ArgumentCaptor<AbstractV2AgentRunner.AgentLogicResult> resultCaptor = ArgumentCaptor
            .forClass(AbstractV2AgentRunner.AgentLogicResult.class);
        verify(listener, timeout(5000)).onResponse(resultCaptor.capture());

        AbstractV2AgentRunner.AgentLogicResult result = resultCaptor.getValue();
        assertNotNull(result);
        assertEquals("end_turn", result.stopReason);
        assertNotNull(result.assistantMessage);
        assertEquals("assistant", result.assistantMessage.getRole());
    }

    // Note: Multi-step ReAct loop tests (tool call -> LLM -> tool call -> LLM) are complex
    // to test in unit tests due to recursive async nature. These scenarios are better
    // covered by integration tests. The basic ReAct flow is covered by the simple tests above.

    @Test
    public void testExecuteAgentLogic_TokenUsageAccumulation() {
        // Arrange
        Map<String, String> params = new HashMap<>();
        params.put("agent_id", "test-agent");

        List<Message> conversationHistory = createConversationHistory();

        // Mock LLM response with token usage
        TokenUsage tokenUsage = TokenUsage.builder().inputTokens(100L).outputTokens(50L).totalTokens(150L).build();
        mockLLMResponseWithTokenUsage(tokenUsage);

        // Mock ModelProvider
        when(modelProvider.mapMessages(anyList(), any())).thenReturn(Map.of("body", "test body"));

        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        // Act
        runner.executeAgentLogic(mlAgent, params, conversationHistory, functionCalling, modelProvider, listener);

        // Assert
        ArgumentCaptor<AbstractV2AgentRunner.AgentLogicResult> resultCaptor = ArgumentCaptor
            .forClass(AbstractV2AgentRunner.AgentLogicResult.class);
        verify(listener, timeout(5000)).onResponse(resultCaptor.capture());

        AbstractV2AgentRunner.AgentLogicResult result = resultCaptor.getValue();
        assertNotNull(result);
        assertNotNull(result.tokenUsage);
        assertEquals(Long.valueOf(100L), result.tokenUsage.getInputTokens());
        assertEquals(Long.valueOf(50L), result.tokenUsage.getOutputTokens());
    }

    @Test
    public void testExecuteAgentLogic_LLMCallFailure() {
        // Arrange
        Map<String, String> params = new HashMap<>();
        params.put("agent_id", "test-agent");

        List<Message> conversationHistory = createConversationHistory();

        // Mock LLM failure
        Exception expectedException = new RuntimeException("LLM call failed");
        doAnswer(invocation -> {
            ActionListener<MLTaskResponse> listener = invocation.getArgument(2);
            listener.onFailure(expectedException);
            return null;
        }).when(client).execute(eq(MLPredictionTaskAction.INSTANCE), any(ActionRequest.class), any());

        // Mock ModelProvider
        when(modelProvider.mapMessages(anyList(), any())).thenReturn(Map.of("body", "test body"));

        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        // Act
        runner.executeAgentLogic(mlAgent, params, conversationHistory, functionCalling, modelProvider, listener);

        // Assert
        verify(listener, timeout(5000)).onFailure(any(Exception.class));
    }

    @Test
    public void testExecuteAgentLogic_TracksToolInteractions() {
        // Arrange
        Map<String, String> params = new HashMap<>();
        params.put("agent_id", "test-agent");

        List<Message> conversationHistory = createConversationHistory();

        // Setup tool
        MLToolSpec toolSpec = new MLToolSpec("test-tool", "test-tool", "test tool", Map.of(), Map.of(), false, Map.of(), null, null);
        when(mlAgent.getTools()).thenReturn(List.of(toolSpec));
        when(toolFactories.get("test-tool")).thenReturn(toolFactory);
        when(toolFactory.create(anyMap())).thenReturn(tool);

        // Mock tool execution
        doAnswer(invocation -> {
            ActionListener<String> listener = invocation.getArgument(1);
            listener.onResponse("Tool output");
            return null;
        }).when(tool).run(anyMap(), any());

        // Mock two LLM calls: first with tool call, second without (final answer)
        mockLLMResponseWithToolCallThenFinalAnswer();

        // Mock ModelProvider
        when(modelProvider.mapMessages(anyList(), any())).thenReturn(Map.of("body", "test body"));
        when(modelProvider.extractMessageFromResponse(any())).thenReturn("{\"role\":\"assistant\",\"content\":[]}");

        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        // Act
        runner.executeAgentLogic(mlAgent, params, conversationHistory, functionCalling, modelProvider, listener);

        // Assert
        ArgumentCaptor<AbstractV2AgentRunner.AgentLogicResult> resultCaptor = ArgumentCaptor
            .forClass(AbstractV2AgentRunner.AgentLogicResult.class);
        verify(listener, timeout(5000)).onResponse(resultCaptor.capture());

        AbstractV2AgentRunner.AgentLogicResult result = resultCaptor.getValue();
        assertNotNull(result);
        assertNotNull(result.toolInteractionMessages);
        assertTrue(result.toolInteractionMessages.size() > 0); // Should have tracked tool interactions
    }

    // ==================== Helper Methods ====================

    private List<Message> createConversationHistory() {
        List<Message> messages = new ArrayList<>();

        Message userMessage = new Message();
        userMessage.setRole("user");
        ContentBlock userBlock = new ContentBlock();
        userBlock.setType(ContentType.TEXT);
        userBlock.setText("What is the weather?");
        userMessage.setContent(List.of(userBlock));

        messages.add(userMessage);
        return messages;
    }

    private void mockLLMResponseWithNoTools() {
        doAnswer(invocation -> {
            ActionListener<MLTaskResponse> listener = invocation.getArgument(2);

            // Create assistant message
            Message assistantMessage = new Message();
            assistantMessage.setRole("assistant");
            ContentBlock block = new ContentBlock();
            block.setType(ContentType.TEXT);
            block.setText("The weather is sunny.");
            assistantMessage.setContent(List.of(block));

            // Mock model provider to return this message
            String messageJson = "{\"role\":\"assistant\",\"content\":[{\"text\":\"The weather is sunny.\"}]}";
            when(modelProvider.extractMessageFromResponse(any())).thenReturn(messageJson);
            when(modelProvider.parseToUnifiedMessage(messageJson)).thenReturn(assistantMessage);

            // Mock function calling to return no tool calls
            when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenReturn(null);

            ModelTensor tensor = ModelTensor.builder().dataAsMap(Map.of("response", "test")).build();
            ModelTensors tensors = ModelTensors.builder().mlModelTensors(List.of(tensor)).build();
            ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(List.of(tensors)).build();
            MLTaskResponse response = MLTaskResponse.builder().output(output).build();

            listener.onResponse(response);
            return null;
        }).when(client).execute(eq(MLPredictionTaskAction.INSTANCE), any(ActionRequest.class), any());
    }

    private void mockLLMResponseWithToolCall() {
        doAnswer(invocation -> {
            ActionListener<MLTaskResponse> listener = invocation.getArgument(2);

            // Create assistant message with tool call
            Message assistantMessage = new Message();
            assistantMessage.setRole("assistant");
            ContentBlock block = new ContentBlock();
            block.setType(ContentType.TEXT);
            block.setText("Let me check the weather.");
            assistantMessage.setContent(List.of(block));

            // Mock model provider
            String messageJson = "{\"role\":\"assistant\",\"content\":[{\"text\":\"Let me check the weather.\"}]}";
            when(modelProvider.extractMessageFromResponse(any())).thenReturn(messageJson);
            when(modelProvider.parseToUnifiedMessage(messageJson)).thenReturn(assistantMessage);

            // Mock function calling to return tool call
            List<Map<String, String>> toolCalls = List.of(Map.of("id", "call-123", "name", "test-tool", "arguments", "{}"));
            when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenReturn(toolCalls);

            ModelTensor tensor = ModelTensor.builder().dataAsMap(Map.of("response", "test")).build();
            ModelTensors tensors = ModelTensors.builder().mlModelTensors(List.of(tensor)).build();
            ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(List.of(tensors)).build();
            MLTaskResponse response = MLTaskResponse.builder().output(output).build();

            listener.onResponse(response);
            return null;
        }).when(client).execute(eq(MLPredictionTaskAction.INSTANCE), any(ActionRequest.class), any());
    }

    private void mockLLMResponseWithTokenUsage(TokenUsage tokenUsage) {
        doAnswer(invocation -> {
            ActionListener<MLTaskResponse> listener = invocation.getArgument(2);

            Message assistantMessage = new Message();
            assistantMessage.setRole("assistant");
            ContentBlock block = new ContentBlock();
            block.setType(ContentType.TEXT);
            block.setText("Response with token usage");
            assistantMessage.setContent(List.of(block));

            String messageJson = "{\"role\":\"assistant\",\"content\":[{\"text\":\"Response with token usage\"}]}";
            when(modelProvider.extractMessageFromResponse(any())).thenReturn(messageJson);
            when(modelProvider.parseToUnifiedMessage(messageJson)).thenReturn(assistantMessage);

            // Mock function calling
            when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenReturn(null);
            when(functionCalling.extractTokenUsage(anyMap())).thenReturn(tokenUsage);

            ModelTensor tensor = ModelTensor.builder().dataAsMap(Map.of("response", "test")).build();
            ModelTensors tensors = ModelTensors.builder().mlModelTensors(List.of(tensor)).build();
            ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(List.of(tensors)).build();
            MLTaskResponse response = MLTaskResponse.builder().output(output).build();

            listener.onResponse(response);
            return null;
        }).when(client).execute(eq(MLPredictionTaskAction.INSTANCE), any(ActionRequest.class), any());
    }

    private void mockLLMResponseWithToolCallThenFinalAnswer() {
        final boolean[] firstCall = { true };

        doAnswer(invocation -> {
            ActionListener<MLTaskResponse> listener = invocation.getArgument(2);

            if (firstCall[0]) {
                // First call: return tool call
                firstCall[0] = false;

                Message assistantMessage = new Message();
                assistantMessage.setRole("assistant");
                ContentBlock block = new ContentBlock();
                block.setType(ContentType.TEXT);
                block.setText("Let me check that.");
                assistantMessage.setContent(List.of(block));

                String messageJson = "{\"role\":\"assistant\",\"content\":[{\"toolUse\":{\"name\":\"test-tool\"}}]}";
                when(modelProvider.extractMessageFromResponse(any())).thenReturn(messageJson);
                when(modelProvider.parseToUnifiedMessage(messageJson)).thenReturn(assistantMessage);

                // Mock function calling to return tool call
                List<Map<String, String>> toolCalls = List
                    .of(Map.of("tool_name", "test-tool", "tool_input", "{}", "tool_call_id", "call-1"));
                when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenReturn(toolCalls);

                // Mock supply for tool results
                org.opensearch.ml.engine.function_calling.LLMMessage llmMsg = mock(
                    org.opensearch.ml.engine.function_calling.LLMMessage.class
                );
                when(llmMsg.getRole()).thenReturn("user");
                when(llmMsg.getResponse()).thenReturn("{\"role\":\"user\",\"content\":[{\"toolResult\":{}}]}");
                when(functionCalling.supply(anyList())).thenReturn(List.of(llmMsg));

                Message toolResultMsg = new Message();
                toolResultMsg.setRole("user");
                when(modelProvider.parseToUnifiedMessage("{\"role\":\"user\",\"content\":[{\"toolResult\":{}}]}"))
                    .thenReturn(toolResultMsg);

                ModelTensor tensor = ModelTensor.builder().dataAsMap(Map.of("response", "test")).build();
                ModelTensors tensors = ModelTensors.builder().mlModelTensors(List.of(tensor)).build();
                ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(List.of(tensors)).build();
                MLTaskResponse response = MLTaskResponse.builder().output(output).build();

                listener.onResponse(response);
            } else {
                // Second call: return final answer with no tool calls
                Message assistantMessage = new Message();
                assistantMessage.setRole("assistant");
                ContentBlock block = new ContentBlock();
                block.setType(ContentType.TEXT);
                block.setText("The answer is...");
                assistantMessage.setContent(List.of(block));

                String messageJson = "{\"role\":\"assistant\",\"content\":[{\"text\":\"The answer is...\"}]}";
                when(modelProvider.extractMessageFromResponse(any())).thenReturn(messageJson);
                when(modelProvider.parseToUnifiedMessage(messageJson)).thenReturn(assistantMessage);

                // No tool calls this time
                when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenReturn(null);

                ModelTensor tensor = ModelTensor.builder().dataAsMap(Map.of("response", "test")).build();
                ModelTensors tensors = ModelTensors.builder().mlModelTensors(List.of(tensor)).build();
                ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(List.of(tensors)).build();
                MLTaskResponse response = MLTaskResponse.builder().output(output).build();

                listener.onResponse(response);
            }
            return null;
        }).when(client).execute(eq(MLPredictionTaskAction.INSTANCE), any(ActionRequest.class), any());
    }

    // ==================== Empty model replies ====================

    /**
     * Stubs one LLM reply per call: {@code emptyReplies[i]} true means call i returns a reply with
     * no text and no tool calls (the provider parses it to null). Calls past the array get a normal reply.
     */
    private AtomicInteger mockLLMReplies(String finishReason, boolean... emptyReplies) {
        AtomicInteger calls = new AtomicInteger();
        Message full = new Message();
        full.setRole("assistant");
        ContentBlock block = new ContentBlock();
        block.setType(ContentType.TEXT);
        block.setText("The weather is sunny.");
        full.setContent(List.of(block));
        when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenReturn(null);
        when(modelProvider.extractFinishReason(any())).thenReturn(finishReason);
        when(modelProvider.classifyFinishReason(any())).thenCallRealMethod();
        when(modelProvider.isEmptyReply(any())).thenReturn(true);
        when(modelProvider.mapMessages(anyList(), any())).thenReturn(Map.of("body", "test body"));
        doAnswer(invocation -> {
            ActionListener<MLTaskResponse> listener = invocation.getArgument(2);
            int call = calls.getAndIncrement();
            boolean empty = call < emptyReplies.length && emptyReplies[call];
            String messageJson = "{\"call\":" + call + "}";
            when(modelProvider.extractMessageFromResponse(any())).thenReturn(messageJson);
            when(modelProvider.parseToUnifiedMessage(messageJson)).thenReturn(empty ? null : full);
            ModelTensor tensor = ModelTensor.builder().dataAsMap(Map.of("response", "test")).build();
            ModelTensors tensors = ModelTensors.builder().mlModelTensors(List.of(tensor)).build();
            listener
                .onResponse(MLTaskResponse.builder().output(ModelTensorOutput.builder().mlModelOutputs(List.of(tensors)).build()).build());
            return null;
        }).when(client).execute(eq(MLPredictionTaskAction.INSTANCE), any(ActionRequest.class), any());
        return calls;
    }

    private Map<String, String> agentParams() {
        Map<String, String> params = new HashMap<>();
        params.put("agent_id", "test-agent");
        return params;
    }

    @Test
    public void testEmptyReplyIsRetriedOnceThenSucceeds() {
        AtomicInteger calls = mockLLMReplies("stop", true, false);
        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        runner.executeAgentLogic(mlAgent, agentParams(), createConversationHistory(), functionCalling, modelProvider, listener);

        ArgumentCaptor<AbstractV2AgentRunner.AgentLogicResult> result = ArgumentCaptor
            .forClass(AbstractV2AgentRunner.AgentLogicResult.class);
        verify(listener, timeout(5000)).onResponse(result.capture());
        assertEquals("end_turn", result.getValue().stopReason);
        assertEquals(2, calls.get());
        verify(listener, never()).onFailure(any());
    }

    @Test
    public void testRetriedEmptyReplyDoesNotUseAnIteration() {
        // Replies: empty, then a tool call, then the final answer. With max_iteration=2 the run only ends
        // with end_turn if the retry gave its step back; otherwise the tool-call reply hits the limit.
        // The tool itself is not registered, which is fine: a missing tool still yields a result and the loop goes on.
        AtomicInteger calls = mockLLMReplies("stop", true, false, false);
        List<Map<String, String>> toolCalls = List.of(Map.of("tool_name", "test-tool", "tool_input", "{}", "tool_call_id", "call-1"));
        when(functionCalling.handle(any(ModelTensorOutput.class), anyMap())).thenAnswer(invocation -> calls.get() == 2 ? toolCalls : null);
        LLMMessage toolResult = mock(LLMMessage.class);
        when(toolResult.getResponse()).thenReturn("{\"role\":\"user\",\"content\":[{\"toolResult\":{}}]}");
        when(functionCalling.supply(anyList())).thenReturn(List.of(toolResult));
        Map<String, String> params = agentParams();
        params.put("max_iteration", "2");
        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        runner.executeAgentLogic(mlAgent, params, createConversationHistory(), functionCalling, modelProvider, listener);

        ArgumentCaptor<AbstractV2AgentRunner.AgentLogicResult> result = ArgumentCaptor
            .forClass(AbstractV2AgentRunner.AgentLogicResult.class);
        verify(listener, timeout(5000)).onResponse(result.capture());
        assertEquals("end_turn", result.getValue().stopReason);
        assertEquals(3, calls.get());
        verify(listener, never()).onFailure(any());
    }

    @Test
    public void testSecondEmptyReplyFailsWithAClearMessage() {
        AtomicInteger calls = mockLLMReplies("stop", true, true);
        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        runner.executeAgentLogic(mlAgent, agentParams(), createConversationHistory(), functionCalling, modelProvider, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener, timeout(5000)).onFailure(failure.capture());
        assertEquals("only one retry", 2, calls.get());
        assertTrue(failure.getValue().getMessage().startsWith("The model returned an empty response"));
        assertEquals(RestStatus.BAD_GATEWAY, ((OpenSearchStatusException) failure.getValue()).status());
    }

    @Test
    public void testEmptyReplyAtTheTokenLimitFailsWithoutRetrying() {
        AtomicInteger calls = mockLLMReplies("length", true, false);
        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        runner.executeAgentLogic(mlAgent, agentParams(), createConversationHistory(), functionCalling, modelProvider, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener, timeout(5000)).onFailure(failure.capture());
        assertEquals("the same request would hit the same limit", 1, calls.get());
        assertTrue(failure.getValue().getMessage().contains("increase max_tokens"));
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) failure.getValue()).status());
    }

    @Test
    public void testUnreadableReplyIsAFormatErrorNotRetried() {
        // The provider can't parse the reply but says it isn't empty, e.g. content in a shape it doesn't handle.
        AtomicInteger calls = mockLLMReplies("stop", true, false);
        when(modelProvider.isEmptyReply(any())).thenReturn(false);
        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);

        runner.executeAgentLogic(mlAgent, agentParams(), createConversationHistory(), functionCalling, modelProvider, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener, timeout(5000)).onFailure(failure.capture());
        assertEquals(1, calls.get());
        assertTrue(failure.getValue().getMessage().contains("failed to parse message JSON"));
    }

    @Test
    public void testHandleEmptyReplyRetriesOnlyOnceAndOnlyWhenRetryable() {
        ActionListener<AbstractV2AgentRunner.AgentLogicResult> listener = mock(ActionListener.class);
        AtomicInteger retries = new AtomicInteger();

        runner
            .handleEmptyReply(
                new EmptyModelResponseException("P", "stop", FinishReasonKind.NORMAL),
                false,
                "a",
                listener,
                retries::incrementAndGet
            );
        assertEquals(1, retries.get());
        verify(listener, never()).onFailure(any());

        runner
            .handleEmptyReply(
                new EmptyModelResponseException("P", "stop", FinishReasonKind.NORMAL),
                true,
                "a",
                listener,
                retries::incrementAndGet
            );
        runner
            .handleEmptyReply(
                new EmptyModelResponseException("P", "SAFETY", FinishReasonKind.BLOCKED),
                false,
                "a",
                listener,
                retries::incrementAndGet
            );
        assertEquals(1, retries.get());
        verify(listener, times(2)).onFailure(any());
    }
}
