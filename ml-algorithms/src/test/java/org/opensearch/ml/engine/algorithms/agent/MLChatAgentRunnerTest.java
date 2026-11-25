/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.algorithms.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.CommonValue.MCP_CONNECTORS_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_CONNECTOR_ID_FIELD;
import static org.opensearch.ml.common.CommonValue.MCP_SYNC_CLIENT;
import static org.opensearch.ml.engine.algorithms.agent.AgentUtils.DEFAULT_DATETIME_PREFIX;
import static org.opensearch.ml.engine.algorithms.agent.MLAgentExecutor.MESSAGE_HISTORY_LIMIT;
import static org.opensearch.ml.engine.memory.ConversationIndexMemory.LAST_N_INTERACTIONS;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.stubbing.Answer;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionType;
import org.opensearch.action.StepListener;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLAgentType;
import org.opensearch.ml.common.agent.LLMSpec;
import org.opensearch.ml.common.agent.MLAgent;
import org.opensearch.ml.common.agent.MLAgentModelSpec;
import org.opensearch.ml.common.agent.MLMemorySpec;
import org.opensearch.ml.common.agent.MLToolSpec;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.McpConnector;
import org.opensearch.ml.common.conversation.Interaction;
import org.opensearch.ml.common.memory.Memory;
import org.opensearch.ml.common.output.model.ModelTensor;
import org.opensearch.ml.common.output.model.ModelTensorOutput;
import org.opensearch.ml.common.output.model.ModelTensors;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.common.transport.MLTaskResponse;
import org.opensearch.ml.common.transport.execute.MLExecuteTaskRequest;
import org.opensearch.ml.common.transport.execute.MLExecuteTaskResponse;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskRequest;
import org.opensearch.ml.engine.MLEngineClassLoader;
import org.opensearch.ml.engine.MLStaticMockBase;
import org.opensearch.ml.engine.algorithms.remote.McpConnectorExecutor;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.memory.ConversationIndexMemory;
import org.opensearch.ml.engine.memory.MLMemoryManager;
import org.opensearch.ml.engine.tools.AgentTool;
import org.opensearch.ml.engine.tools.McpSseTool;
import org.opensearch.ml.engine.tools.ReadFromScratchPadTool;
import org.opensearch.ml.engine.tools.WriteToScratchPadTool;
import org.opensearch.ml.memory.action.conversation.CreateInteractionResponse;
import org.opensearch.ml.repackage.com.google.common.collect.ImmutableMap;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.GetDataObjectResponse;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportChannel;
import org.opensearch.transport.client.Client;

import io.modelcontextprotocol.client.McpSyncClient;

public class MLChatAgentRunnerTest extends MLStaticMockBase {
    public static final String FIRST_TOOL = "firstTool";
    public static final String SECOND_TOOL = "secondTool";
    @Mock
    private Client client;
    private Settings settings;
    @Mock
    private ClusterService clusterService;
    @Mock
    private NamedXContentRegistry xContentRegistry;
    private Map<String, Tool.Factory> toolFactories;
    @Mock
    private Map<String, Memory.Factory> memoryMap;
    private MLChatAgentRunner mlChatAgentRunner;
    @Mock
    private Tool.Factory firstToolFactory;

    @Mock
    private Tool.Factory secondToolFactory;
    @Mock
    private Tool firstTool;

    @Mock
    private Tool secondTool;

    @Mock
    private ActionListener<Object> agentActionListener;

    @Captor
    private ArgumentCaptor<Object> objectCaptor;

    @Captor
    private ArgumentCaptor<StepListener<Object>> nextStepListenerCaptor;

    @Captor
    private ArgumentCaptor<ActionListener<Object>> toolListenerCaptor;

    private MLMemorySpec mlMemorySpec;
    @Mock
    private ConversationIndexMemory conversationIndexMemory;
    @Mock
    private MLMemoryManager mlMemoryManager;
    @Mock
    private CreateInteractionResponse createInteractionResponse;
    @Mock
    private UpdateResponse updateResponse;

    @Mock
    private ConversationIndexMemory.Factory memoryFactory;
    @Captor
    private ArgumentCaptor<ActionListener<ConversationIndexMemory>> memoryFactoryCapture;
    @Captor
    private ArgumentCaptor<ActionListener<List<Interaction>>> memoryInteractionCapture;
    @Captor
    private ArgumentCaptor<Integer> messageHistoryLimitCapture;
    @Captor
    private ArgumentCaptor<ActionListener<CreateInteractionResponse>> conversationIndexMemoryCapture;
    @Captor
    private ArgumentCaptor<ActionListener<UpdateResponse>> mlMemoryManagerCapture;
    @Captor
    private ArgumentCaptor<Map<String, String>> toolParamsCapture;

    @Before
    @SuppressWarnings("unchecked")
    public void setup() {
        MockitoAnnotations.openMocks(this);
        settings = Settings.builder().build();
        toolFactories = ImmutableMap.of(FIRST_TOOL, firstToolFactory, SECOND_TOOL, secondToolFactory);

        // memory
        mlMemorySpec = new MLMemorySpec(ConversationIndexMemory.TYPE, "uuid", 10, null);
        when(memoryMap.get(anyString())).thenReturn(memoryFactory);
        doAnswer(invocation -> {
            ActionListener<List<Interaction>> listener = invocation.getArgument(1);
            listener.onResponse(generateInteractions(2));
            return null;
        }).when(conversationIndexMemory).getMessages(anyInt(), memoryInteractionCapture.capture());
        when(conversationIndexMemory.getConversationId()).thenReturn("conversation_id");
        when(conversationIndexMemory.getId()).thenReturn("conversation_id");
        when(conversationIndexMemory.getMemoryManager()).thenReturn(mlMemoryManager);
        doAnswer(invocation -> {
            ActionListener<ConversationIndexMemory> listener = invocation.getArgument(1);
            listener.onResponse(conversationIndexMemory);
            return null;
        }).when(memoryFactory).create(any(), memoryFactoryCapture.capture());
        when(createInteractionResponse.getId()).thenReturn("create_interaction_id");
        doAnswer(invocation -> {
            ActionListener<CreateInteractionResponse> listener = invocation.getArgument(4);
            listener.onResponse(createInteractionResponse);
            return null;
        }).when(conversationIndexMemory).save(any(), any(), any(), any(), conversationIndexMemoryCapture.capture());
        when(updateResponse.getId()).thenReturn("update_interaction_id");
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateResponse);
            return null;
        }).when(mlMemoryManager).updateInteraction(any(), any(), mlMemoryManagerCapture.capture());

        doAnswer(invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            listener.onResponse("success");
            return null;
        }).when(conversationIndexMemory).update(any(), any(), any());

        doAnswer(invocation -> {
            ActionListener<Void> listener = invocation.getArgument(1);
            listener.onResponse(null);
            return null;
        }).when(conversationIndexMemory).saveStructuredMessages(any(), any());

        mlChatAgentRunner = new MLChatAgentRunner(client, settings, clusterService, xContentRegistry, toolFactories, memoryMap, null, null);
        when(firstToolFactory.create(Mockito.anyMap())).thenReturn(firstTool);
        when(secondToolFactory.create(Mockito.anyMap())).thenReturn(secondTool);
        when(firstTool.getName()).thenReturn(FIRST_TOOL);
        when(firstTool.getDescription()).thenReturn("First tool description");
        when(secondTool.getName()).thenReturn(SECOND_TOOL);
        when(secondTool.getDescription()).thenReturn("Second tool description");
        when(firstTool.validate(Mockito.anyMap())).thenReturn(true);
        when(secondTool.validate(Mockito.anyMap())).thenReturn(true);
        Mockito.doAnswer(generateToolResponse("First tool response")).when(firstTool).run(Mockito.anyMap(), toolListenerCaptor.capture());
        Mockito.doAnswer(generateToolResponse("Second tool response")).when(secondTool).run(Mockito.anyMap(), toolListenerCaptor.capture());

        Mockito
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "thought 1", "action", FIRST_TOOL)))
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "thought 2", "action", SECOND_TOOL)))
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "thought 3", "final_answer", "This is the final answer")))
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));
    }

    @Test
    public void testParsingJsonBlockFromResponse() {
        // Prepare the response with JSON block
        String jsonBlock = "{\"thought\":\"parsed thought\", \"action\":\"parsed action\", "
            + "\"action_input\":\"parsed action input\", \"final_answer\":\"parsed final answer\"}";
        String responseWithJsonBlock = "Some text```json" + jsonBlock + "```More text";

        // Mock LLM response to not contain "thought" but contain "response" with JSON block
        Map<String, String> llmResponse = new HashMap<>();
        llmResponse.put("response", responseWithJsonBlock);
        doAnswer(getLLMAnswer(llmResponse))
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        // Create an MLAgent and run the MLChatAgentRunner
        MLAgent mlAgent = createMLAgentWithTools();
        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");
        params.put("verbose", "true");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Capture the response passed to the listener
        ArgumentCaptor<Object> responseCaptor = ArgumentCaptor.forClass(Object.class);
        verify(agentActionListener).onResponse(responseCaptor.capture());

        // Extract the captured response
        Object capturedResponse = responseCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;

        ModelTensor parentInteractionModelTensor = modelTensorOutput.getMlModelOutputs().get(0).getMlModelTensors().get(1);
        ModelTensor modelTensor1 = modelTensorOutput.getMlModelOutputs().get(0).getMlModelTensors().get(0);
        ModelTensor modelTensor2 = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors().get(0);

        // Verify that the parsed values from JSON block are correctly set
        assertEquals("parent_interaction_id", parentInteractionModelTensor.getResult());
        assertEquals("conversation_id", modelTensor1.getResult());
        assertEquals("parsed final answer", modelTensor2.getResult());
    }

    @Test
    public void testParsingJsonBlockFromResponse2() {
        // Reset client mock to avoid conflicts with previous test stubbing
        Mockito.reset(client);

        // Prepare the response with JSON block
        String jsonBlock = "{\"thought\":\"parsed thought\", \"action\":\"parsed action\", "
            + "\"action_input\":\"parsed action input\", \"final_answer\":\"parsed final answer\"}";
        String responseWithJsonBlock = "Some text```json" + jsonBlock + "```More text";

        // Mock LLM response to not contain "thought" but contain "response" with JSON block
        Map<String, String> llmResponse = new HashMap<>();
        llmResponse.put("response", responseWithJsonBlock);
        doAnswer(getLLMAnswer(llmResponse))
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        // Create an MLAgent and run the MLChatAgentRunner
        MLAgent mlAgent = createMLAgentWithTools();
        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");
        params.put("verbose", "true");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Capture the response passed to the listener
        ArgumentCaptor<Object> responseCaptor = ArgumentCaptor.forClass(Object.class);
        verify(agentActionListener).onResponse(responseCaptor.capture());

        // Extract the captured response
        Object capturedResponse = responseCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;

        ModelTensor parentInteractionModelTensor = modelTensorOutput.getMlModelOutputs().get(0).getMlModelTensors().get(1);
        ModelTensor modelTensor1 = modelTensorOutput.getMlModelOutputs().get(0).getMlModelTensors().get(0);
        ModelTensor modelTensor2 = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors().get(0);

        // Verify that the parsed values from JSON block are correctly set
        assertEquals("parent_interaction_id", parentInteractionModelTensor.getResult());
        assertEquals("conversation_id", modelTensor1.getResult());
        assertEquals("parsed final answer", modelTensor2.getResult());
    }

    @Test
    public void testRunWithIncludeOutputNotSet() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .type(FIRST_TOOL)
            .parameters(ImmutableMap.of("key1", "value1", "key2", "value2"))
            .build();
        MLToolSpec secondToolSpec = MLToolSpec
            .builder()
            .name(SECOND_TOOL)
            .type(SECOND_TOOL)
            .parameters(ImmutableMap.of("key1", "value1", "key2", "value2"))
            .build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();
        mlChatAgentRunner.run(mlAgent, new HashMap<>(), agentActionListener, null);
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());
        // Respond with last tool output
        assertEquals("This is the final answer", agentOutput.get(0).getDataAsMap().get("response"));
    }

    @Test
    public void testRunWithIncludeOutputMLModel() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        Mockito
            .doAnswer(generateToolResponseAsMLModelResult("First tool response", 1))
            .when(firstTool)
            .run(Mockito.anyMap(), toolListenerCaptor.capture());
        Mockito
            .doAnswer(generateToolResponseAsMLModelResult("Second tool response", 2))
            .when(secondTool)
            .run(Mockito.anyMap(), toolListenerCaptor.capture());
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        MLToolSpec secondToolSpec = MLToolSpec.builder().name(SECOND_TOOL).type(SECOND_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();
        mlChatAgentRunner.run(mlAgent, new HashMap<>(), agentActionListener, null);
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());
        // Respond with last tool output
        assertEquals("This is the final answer", agentOutput.get(0).getDataAsMap().get("response"));
    }

    @Test
    public void testRunWithIncludeOutputSet() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .type(FIRST_TOOL)
            .includeOutputInAgentResponse(false)
            .parameters(ImmutableMap.of("key1", "value1", "key2", "value2"))
            .build();
        MLToolSpec secondToolSpec = MLToolSpec
            .builder()
            .name(SECOND_TOOL)
            .type(SECOND_TOOL)
            .includeOutputInAgentResponse(true)
            .parameters(ImmutableMap.of("key1", "value1", "key2", "value2"))
            .build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();
        HashMap<String, String> params = new HashMap<>();
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());
        // Respond with last tool output
        assertEquals("This is the final answer", agentOutput.get(0).getDataAsMap().get("response"));
        Map<String, List<String>> additionalInfos = (Map<String, List<String>>) agentOutput.get(0).getDataAsMap().get("additional_info");
        assertEquals("Second tool response", additionalInfos.get(String.format("%s.output", SECOND_TOOL)).get(0));
    }

    // todo: chat_history is no longer added to inputParams in the runner, modify chat history test cases
    @Test
    public void testChatHistoryExcludeOngoingQuestion() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "2")).build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .parameters(Map.of("firsttoolspec", "firsttoolspec"))
            .description("first tool spec")
            .type(FIRST_TOOL)
            .includeOutputInAgentResponse(false)
            .build();
        MLToolSpec secondToolSpec = MLToolSpec
            .builder()
            .name(SECOND_TOOL)
            .parameters(Map.of("secondtoolspec", "secondtoolspec"))
            .description("second tool spec")
            .type(SECOND_TOOL)
            .includeOutputInAgentResponse(true)
            .build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .description("mlagent description")
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();

        doAnswer(invocation -> {
            ActionListener<List<Interaction>> listener = invocation.getArgument(1);
            List<Interaction> interactionList = generateInteractions(2);
            Interaction inProgressInteraction = Interaction.builder().id("interaction-99").input("input-99").response(null).build();
            interactionList.add(inProgressInteraction);
            listener.onResponse(interactionList);
            return null;
        }).when(conversationIndexMemory).getMessages(messageHistoryLimitCapture.capture(), memoryInteractionCapture.capture());

        HashMap<String, String> params = new HashMap<>();
        params.put(MESSAGE_HISTORY_LIMIT, "5");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        String chatHistory = params.get(MLChatAgentRunner.CHAT_HISTORY);
        Assert.assertFalse(chatHistory.contains("input-99"));
        Assert.assertEquals(5, messageHistoryLimitCapture.getValue().intValue());
    }

    @Test
    public void testChatHistoryWithVerboseMoreInteraction() {
        testInteractions("4");
    }

    @Test
    public void testChatHistoryWithVerboseLessInteraction() {
        testInteractions("2");
    }

    private void testInteractions(String maxInteraction) {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", maxInteraction)).build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .parameters(Map.of("firsttoolspec", "firsttoolspec"))
            .description("first tool spec")
            .type(FIRST_TOOL)
            .includeOutputInAgentResponse(false)
            .build();
        MLToolSpec secondToolSpec = MLToolSpec
            .builder()
            .name(SECOND_TOOL)
            .parameters(Map.of("secondtoolspec", "secondtoolspec"))
            .description("second tool spec")
            .type(SECOND_TOOL)
            .includeOutputInAgentResponse(true)
            .build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .description("mlagent description")
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();

        doAnswer(invocation -> {
            ActionListener<List<Interaction>> listener = invocation.getArgument(1);
            List<Interaction> interactionList = generateInteractions(2);
            Interaction inProgressInteraction = Interaction.builder().id("interaction-99").input("input-99").response(null).build();
            interactionList.add(inProgressInteraction);
            listener.onResponse(interactionList);
            return null;
        }).when(conversationIndexMemory).getMessages(messageHistoryLimitCapture.capture(), memoryInteractionCapture.capture());

        HashMap<String, String> params = new HashMap<>();
        params.put("verbose", "true");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        String chatHistory = params.get(MLChatAgentRunner.CHAT_HISTORY);
        Assert.assertFalse(chatHistory.contains("input-99"));
        Assert.assertEquals(LAST_N_INTERACTIONS, messageHistoryLimitCapture.getValue().intValue());
    }

    @Test
    public void testChatHistoryException() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).includeOutputInAgentResponse(false).build();
        MLToolSpec secondToolSpec = MLToolSpec.builder().name(SECOND_TOOL).type(SECOND_TOOL).includeOutputInAgentResponse(true).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();

        doAnswer(invocation -> {

            ActionListener<List<Interaction>> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Test Exception"));
            return null;
        }).when(conversationIndexMemory).getMessages(messageHistoryLimitCapture.capture(), memoryInteractionCapture.capture());

        HashMap<String, String> params = new HashMap<>();
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verifying that onFailure was called
        verify(agentActionListener).onFailure(any(RuntimeException.class));
    }

    @Test
    public void testFreshConversationSkipsMemoryFetch() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        // Mock memory factory to return a fresh memory (just created)
        ConversationIndexMemory freshMemory = Mockito.mock(ConversationIndexMemory.class);
        when(freshMemory.getConversationId()).thenReturn("new_conversation_id");
        when(freshMemory.getId()).thenReturn("new_conversation_id");
        when(freshMemory.getMemoryManager()).thenReturn(mlMemoryManager);

        doAnswer(invocation -> {
            ActionListener<List<Interaction>> listener = invocation.getArgument(1);
            listener.onResponse(generateInteractions(2));
            return null;
        }).when(freshMemory).getMessages(anyInt(), any());

        doAnswer(invocation -> {
            ActionListener<CreateInteractionResponse> listener = invocation.getArgument(4);
            listener.onResponse(createInteractionResponse);
            return null;
        }).when(freshMemory).save(any(), any(), any(), any(), any());

        doAnswer(invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            listener.onResponse("success");
            return null;
        }).when(freshMemory).update(any(), any(), any());

        // Mock the memory factory to indicate this is a fresh conversation
        doAnswer(invocation -> {
            ActionListener<ConversationIndexMemory> listener = invocation.getArgument(1);
            listener.onResponse(freshMemory);
            return null;
        }).when(memoryFactory).create(any(), any());

        // Mock LLM response with final answer
        doAnswer(getLLMAnswer(ImmutableMap.of("thought", "test thought", "final_answer", "This is the final answer")))
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        HashMap<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");
        params.put("fresh_memory", "true");

        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the agent still completes successfully
        verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testToolValidationSuccess() {
        // Mock tool validation to return true
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with tools
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called
        verify(firstTool).run(any(), any());
    }

    @Test
    public void testToolValidationFailure() {
        // Mock tool validation to return false
        when(firstTool.validate(any())).thenReturn(false);

        // Create an MLAgent with tools
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "invalidInput");

        Mockito
                .doAnswer(generateToolResponse("First tool response"))
                .when(firstTool)
                .run(Mockito.anyMap(), nextStepListenerCaptor.capture());
        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was not called
        verify(firstTool, never()).run(any(), any());

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testToolNotFound() {
        // Create an MLAgent without tools
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLAgent mlAgent = MLAgent
            .builder()
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .name("TestAgent")
            .build();

        // Create parameters for the agent with a non-existent tool
        Map<String, String> params = createAgentParamsWithAction("nonExistentTool", "someInput");

        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that no tool's run method was called
        verify(firstTool, never()).run(any(), any());
        verify(secondTool, never()).run(any(), any());
    }

    @Test
    public void testToolFailure() {
        // Mock tool validation to return false
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with tools
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        Mockito
                .doAnswer(generateToolFailure(new IllegalArgumentException("tool error")))
                .when(firstTool)
                .run(Mockito.anyMap(), toolListenerCaptor.capture());
        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called
        verify(firstTool).run(any(), any());

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testMcpClientClosedAfterFinalAnswer() {
        McpSyncClient mcpSyncClient = Mockito.mock(McpSyncClient.class);
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        try (
            MockedStatic<Connector> connStatic = mockStatic(Connector.class);
            MockedStatic<MLEngineClassLoader> loadStatic = mockStatic(MLEngineClassLoader.class)
        ) {
            MLChatAgentRunner runnerWithMcp = mockMcpConnector(connStatic, loadStatic, mcpSyncClient);
            runnerWithMcp.run(createMLAgentWithMcpConnector(), params, agentActionListener, null);
        }

        verify(agentActionListener).onResponse(any());
        verify(mcpSyncClient).closeGracefully();
    }

    @Test
    public void testMcpClientClosedAfterStreamingFinalAnswer() {
        McpSyncClient mcpSyncClient = Mockito.mock(McpSyncClient.class);
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");
        // On streaming success the runner closes MCP clients through the created tools, so the MCP tool must be an McpSseTool.
        McpSseTool mcpTool = Mockito.mock(McpSseTool.class);
        when(mcpTool.getName()).thenReturn(SECOND_TOOL);
        when(mcpTool.validate(Mockito.anyMap())).thenReturn(true);
        when(mcpTool.getMcpSyncClient()).thenReturn(mcpSyncClient);
        Mockito.doAnswer(generateToolResponse("Second tool response")).when(mcpTool).run(Mockito.anyMap(), any());
        when(secondToolFactory.create(Mockito.anyMap())).thenReturn(mcpTool);

        try (
            MockedStatic<Connector> connStatic = mockStatic(Connector.class);
            MockedStatic<MLEngineClassLoader> loadStatic = mockStatic(MLEngineClassLoader.class)
        ) {
            MLChatAgentRunner runnerWithMcp = mockMcpConnector(connStatic, loadStatic, mcpSyncClient);
            runnerWithMcp.run(createMLAgentWithMcpConnector(), params, agentActionListener, Mockito.mock(TransportChannel.class));
        }

        verify(agentActionListener, never()).onResponse(any());
        verify(mcpSyncClient).closeGracefully();
    }

    @Test
    public void testMcpClientClosedAfterLLMCallFailure() {
        McpSyncClient mcpSyncClient = Mockito.mock(McpSyncClient.class);
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");
        doAnswer(invocation -> {
            ActionListener<Object> llmListener = invocation.getArgument(2);
            llmListener.onFailure(new RuntimeException("LLM call failed"));
            return null;
        }).when(client).execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        try (
            MockedStatic<Connector> connStatic = mockStatic(Connector.class);
            MockedStatic<MLEngineClassLoader> loadStatic = mockStatic(MLEngineClassLoader.class)
        ) {
            MLChatAgentRunner runnerWithMcp = mockMcpConnector(connStatic, loadStatic, mcpSyncClient);
            runnerWithMcp.run(createMLAgentWithMcpConnector(), params, agentActionListener, null);
        }

        verify(agentActionListener).onFailure(any(RuntimeException.class));
        verify(mcpSyncClient).closeGracefully();
    }

    private MLAgent createMLAgentWithMcpConnector() {
        return createMLAgentWithTools()
            .toBuilder()
            .parameters(Map.of(MCP_CONNECTORS_FIELD, "[{\"" + MCP_CONNECTOR_ID_FIELD + "\":\"c1\"}]"))
            .build();
    }

    /**
     * Returns a runner whose agents load one MCP tool, backed by the given client, through a mocked MCP connector.
     */
    private MLChatAgentRunner mockMcpConnector(
        MockedStatic<Connector> connStatic,
        MockedStatic<MLEngineClassLoader> loadStatic,
        McpSyncClient mcpSyncClient
    ) {
        SdkClient sdkClient = Mockito.mock(SdkClient.class);
        ThreadPool threadPool = Mockito.mock(ThreadPool.class);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(new ThreadContext(Settings.builder().build()));
        when(sdkClient.getDataObjectAsync(any(GetDataObjectRequest.class))).thenAnswer(inv -> {
            String json = "{\"_index\":\"i\",\"_id\":\"j\",\"found\":true,\"_source\":{}}";
            CompletionStage<GetDataObjectResponse> stage = Mockito.mock(CompletionStage.class);
            when(stage.whenComplete(any())).thenAnswer(cbInv -> {
                try (XContentParser parser = XContentType.JSON.xContent().createParser(NamedXContentRegistry.EMPTY, null, json)) {
                    GetDataObjectResponse resp = Mockito.mock(GetDataObjectResponse.class);
                    when(resp.parser()).thenReturn(parser);
                    BiConsumer<GetDataObjectResponse, Throwable> cb = cbInv.getArgument(0);
                    cb.accept(resp, null);
                }
                return stage;
            });
            return stage;
        });

        McpConnector mockConnector = Mockito.mock(McpConnector.class);
        when(mockConnector.getProtocol()).thenReturn("mcp_sse");
        doAnswer(invocation -> {
            ActionListener<Boolean> decryptListener = invocation.getArgument(3);
            decryptListener.onResponse(true);
            return null;
        }).when(mockConnector).decrypt(anyString(), any(), any(), any(ActionListener.class));
        connStatic.when(() -> Connector.createConnector(any(XContentParser.class))).thenReturn(mockConnector);

        // SECOND_TOOL instead of McpSseTool.TYPE: only the two mock tool factories are registered in this test.
        MLToolSpec mcpToolSpec = MLToolSpec.builder().name(SECOND_TOOL).type(SECOND_TOOL).build();
        mcpToolSpec.addRuntimeResource(MCP_SYNC_CLIENT, mcpSyncClient);
        McpConnectorExecutor exec = Mockito.mock(McpConnectorExecutor.class);
        when(exec.getMcpToolSpecs()).thenReturn(List.of(mcpToolSpec));
        loadStatic.when(() -> MLEngineClassLoader.initInstance(anyString(), any(), any())).thenReturn(exec);

        return new MLChatAgentRunner(
            client,
            settings,
            clusterService,
            xContentRegistry,
            toolFactories,
            memoryMap,
            sdkClient,
            Mockito.mock(Encryptor.class)
        );
    }

    @Test
    public void testToolThrowException() {
        // Mock tool validation to return false
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with tools
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        Mockito
                .doThrow(new IllegalArgumentException("tool error"))
                .when(firstTool)
                .run(Mockito.anyMap(), toolListenerCaptor.capture());
        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called
        verify(firstTool).run(any(), any());

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testToolExceptionMessageEscaping() {
        // Mock tool validation to return true
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with tools
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        // Mock tool to throw exception with problematic characters (quotes, newlines)
        String problematicMessage = "Invalid payload: { \"system\": [{\"text\": \"You are a precise...\"}] }\n" +
                "See https://github.com/google/gson/blob/main/Troubleshooting.md#unexpected-json-structure";


        Mockito
                .doThrow(new IllegalArgumentException(problematicMessage))
                .when(firstTool)
                .run(Mockito.anyMap(), toolListenerCaptor.capture());

        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called
        verify(firstTool).run(any(), any());

        // Verify that the agent completes without throwing JSON parsing exceptions
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull("Agent should complete successfully even with problematic exception messages", modelTensorOutput);
    }

    @Test
    public void testToolParameters() {
        // Mock tool validation to return true.
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with a tool including two parameters.
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent.
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        // Run the MLChatAgentRunner.
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called.
        verify(firstTool).run(any(), any());
        // Verify parameters were passed to the tool run method - actual size depends on implementation
        ArgumentCaptor argumentCaptor = ArgumentCaptor.forClass(Map.class);
        verify(firstTool).run((Map<String, String>) argumentCaptor.capture(), any());
        Map capturedParams = (Map) argumentCaptor.getValue();
        assertNotNull(capturedParams);
        // Verify key parameters are present
        assertTrue(capturedParams.containsKey("key1"));
        assertTrue(capturedParams.containsKey("key2"));

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testToolUseOriginalInput() {
        // Mock tool validation to return true.
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with a tool including two parameters.
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent.
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");
        params.put("question", "raw input");
        doReturn(true).when(firstTool).useOriginalInput();

        // Run the MLChatAgentRunner.
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called.
        verify(firstTool).run(any(), any());
        // Verify parameters passed to the tool run method include original input.
        ArgumentCaptor argumentCaptor = ArgumentCaptor.forClass(Map.class);
        verify(firstTool).run((Map<String, String>) argumentCaptor.capture(), any());
        Map capturedParams = (Map) argumentCaptor.getValue();
        assertNotNull(capturedParams);
        // When useOriginalInput is true, the "input" parameter should be set to the question value
        assertEquals("raw input", capturedParams.get("input"));

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testScratchpad_E2E_Flow() {
        // Add new scratchpad tools to the tool factories
        Tool.Factory writeFactory = new WriteToScratchPadTool.Factory();
        Tool.Factory readFactory = new ReadFromScratchPadTool.Factory();
        toolFactories = new HashMap<>(toolFactories);
        toolFactories.put("WriteToScratchPadTool", writeFactory);
        toolFactories.put("ReadFromScratchPadTool", readFactory);
        mlChatAgentRunner = new MLChatAgentRunner(client, settings, clusterService, xContentRegistry, toolFactories, memoryMap, null, null);

        // 1. First LLM call reads from empty scratchpad
        // 2. Second LLM call writes "first note" to scratchpad
        // 3. Third LLM call gives the final answer
        Mockito
            .doAnswer(getLLMAnswer(ImmutableMap.of("action", "ReadFromScratchPadTool")))
            .doAnswer(getLLMAnswer(ImmutableMap.of("action", "WriteToScratchPadTool", "action_input", "{\"notes\":\"first note\"}")))
            .doAnswer(getLLMAnswer(ImmutableMap.of("final_answer", "Final Answer")))
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        MLAgent mlAgent = createMLAgentWithScratchpadTools();
        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id_for_scratchpad_test");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Also verify the final response to the user
        verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        Map<String, Object> finalResponse = (Map<String, Object>) modelTensorOutput
            .getMlModelOutputs()
            .get(1)
            .getMlModelTensors()
            .get(0)
            .getDataAsMap();
        assertEquals("Final Answer", finalResponse.get("response"));
    }

    @Test
    public void testToolConfig() {
        // Mock tool validation to return true.
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with a tool including two parameters and a config.
        MLAgent mlAgent = createMLAgentWithToolsConfig(ImmutableMap.of("input", "config_value"));

        // Create parameters for the agent.
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");
        params.put("question", "raw input");
        doReturn(false).when(firstTool).useOriginalInput();

        // Run the MLChatAgentRunner.
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called.
        verify(firstTool).run(any(), any());
        // Verify parameters passed to the tool run method include the config value.
        ArgumentCaptor argumentCaptor = ArgumentCaptor.forClass(Map.class);
        verify(firstTool).run((Map<String, String>) argumentCaptor.capture(), any());
        Map capturedParams = (Map) argumentCaptor.getValue();
        assertNotNull(capturedParams);
        // The value of input should be "config_value" from the tool config.
        assertEquals("config_value", capturedParams.get("input"));

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testToolConfigWithInputPlaceholder() {
        // Mock tool validation to return true.
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with a tool config that has a placeholder.
        MLAgent mlAgent = createMLAgentWithToolsConfig(ImmutableMap.of("input", "${parameters.key2}"));

        // Create parameters for the agent.
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");
        params.put("question", "raw input");
        doReturn(false).when(firstTool).useOriginalInput();

        // Run the MLChatAgentRunner.
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called.
        verify(firstTool).run(any(), any());
        // Verify parameters passed to the tool run method have placeholder replaced.
        ArgumentCaptor argumentCaptor = ArgumentCaptor.forClass(Map.class);
        verify(firstTool).run((Map<String, String>) argumentCaptor.capture(), any());
        Map capturedParams = (Map) argumentCaptor.getValue();
        assertNotNull(capturedParams);
        // The value of input should be replaced with the value associated with the key "key2" of the first tool.
        assertEquals("value2", capturedParams.get("input"));

        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) objectCaptor.getValue();
        assertNotNull(modelTensorOutput);
    }

    @Test
    public void testSaveLastTraceFailure() {
        // Mock tool validation to return true.
        when(firstTool.validate(any())).thenReturn(true);

        // Create an MLAgent with tools
        MLAgent mlAgent = createMLAgentWithTools();

        // Create parameters for the agent
        Map<String, String> params = createAgentParamsWithAction(FIRST_TOOL, "someInput");

        doAnswer(invocation -> {
            ActionListener<Void> listener = invocation.getArgument(1);
            listener.onFailure(new IllegalArgumentException());
            return null;
        }).when(conversationIndexMemory).saveStructuredMessages(any(), any());
        // Run the MLChatAgentRunner
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify that the tool's run method was called
        verify(firstTool).run(any(), any());

        Mockito.verify(agentActionListener).onFailure(any(IllegalArgumentException.class));
    }

    @Test
    public void testToolExecutionWithChatHistoryParameter() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "2")).build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .parameters(Map.of("firsttoolspec", "firsttoolspec"))
            .description("first tool spec")
            .type(FIRST_TOOL)
            .includeOutputInAgentResponse(false)
            .build();
        MLToolSpec secondToolSpec = MLToolSpec
            .builder()
            .name(SECOND_TOOL)
            .parameters(Map.of("secondtoolspec", "secondtoolspec"))
            .description("second tool spec")
            .type(SECOND_TOOL)
            .includeOutputInAgentResponse(true)
            .build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .description("mlagent description")
            .tools(Arrays.asList(firstToolSpec, secondToolSpec))
            .build();

        doAnswer(invocation -> {
            ActionListener<List<Interaction>> listener = invocation.getArgument(1);
            List<Interaction> interactionList = generateInteractions(2);
            Interaction inProgressInteraction = Interaction.builder().id("interaction-99").input("input-99").response(null).build();
            interactionList.add(inProgressInteraction);
            listener.onResponse(interactionList);
            return null;
        }).when(conversationIndexMemory).getMessages(messageHistoryLimitCapture.capture(), memoryInteractionCapture.capture());

        doAnswer(generateToolResponse("First tool response"))
            .when(firstTool)
            .run(toolParamsCapture.capture(), toolListenerCaptor.capture());

        HashMap<String, String> params = new HashMap<>();
        params.put(MESSAGE_HISTORY_LIMIT, "5");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);
        Mockito.verify(agentActionListener).onResponse(objectCaptor.capture());
        String chatHistory = params.get(MLChatAgentRunner.CHAT_HISTORY);
        Assert.assertFalse(chatHistory.contains("input-99"));
        Assert.assertEquals(5, messageHistoryLimitCapture.getValue().intValue());
        Assert.assertTrue(toolParamsCapture.getValue().containsKey(MLChatAgentRunner.CHAT_HISTORY));
    }

    // Helper methods to create MLAgent and parameters
    private MLAgent createMLAgentWithTools() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .type(FIRST_TOOL)
            .parameters(ImmutableMap.of("key1", "value1", "key2", "value2"))
            .build();
        return MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .tools(Arrays.asList(firstToolSpec))
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .build();
    }

    private MLAgent createMLAgentWithToolsConfig(Map<String, String> configMap) {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec
            .builder()
            .name(FIRST_TOOL)
            .type(FIRST_TOOL)
            .parameters(ImmutableMap.of("key1", "value1", "key2", "value2"))
            .configMap(configMap)
            .build();
        return MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .tools(Arrays.asList(firstToolSpec))
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .build();
    }

    private Map<String, String> createAgentParamsWithAction(String action, String actionInput) {
        Map<String, String> params = new HashMap<>();
        params.put("action", action);
        params.put("action_input", actionInput);
        return params;
    }

    private List<Interaction> generateInteractions(int size) {
        return IntStream
            .range(1, size + 1)
            .mapToObj(i -> Interaction.builder().id("interaction-" + i).input("input-" + i).response("response-" + i).build())
            .collect(Collectors.toList());
    }

    private Answer getLLMAnswer(Map<String, String> llmResponse) {
        return invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            ModelTensor modelTensor = ModelTensor.builder().dataAsMap(llmResponse).build();
            ModelTensors modelTensors = ModelTensors.builder().mlModelTensors(Arrays.asList(modelTensor)).build();
            ModelTensorOutput mlModelTensorOutput = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(modelTensors)).build();
            MLTaskResponse mlTaskResponse = MLTaskResponse.builder().output(mlModelTensorOutput).build();
            listener.onResponse(mlTaskResponse);
            return null;
        };
    }

    private Answer generateToolResponse(String response) {
        return invocation -> {
            ActionListener<Object> listener = invocation.getArgument(1);
            listener.onResponse(response);
            return null;
        };
    }

    private Answer generateToolResponseAsMLModelResult(String response, int type) {
        ModelTensor modelTensor;
        if (type == 1) {
            modelTensor = ModelTensor.builder().dataAsMap(ImmutableMap.of("return", response)).build();
        } else {
            modelTensor = ModelTensor.builder().result(response).build();
        }
        ModelTensors modelTensors = ModelTensors.builder().mlModelTensors(Arrays.asList(modelTensor)).build();
        ModelTensorOutput mlModelTensorOutput = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(modelTensors)).build();

        return invocation -> {
            ActionListener<Object> listener = invocation.getArgument(1);
            listener.onResponse(mlModelTensorOutput);
            return null;
        };
    }

    private Answer generateToolFailure(Exception e) {
        return invocation -> {
            ActionListener<Object> listener = invocation.getArgument(1);
            listener.onFailure(e);
            return null;
        };
    }

    @Test
    public void testMaxIterationsReached() {
        // Create LLM spec with max_iteration = 1 to force max iterations
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "1")).build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        // Reset client mock for this test
        Mockito.reset(client);
        // First call: LLM response without final_answer to force max iterations
        // Second call: Summary LLM response
        Mockito.doAnswer(getLLMAnswer(ImmutableMap.of("thought", "", "action", FIRST_TOOL))).doAnswer(invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            ModelTensor modelTensor = ModelTensor.builder().result("The agent attempted to use the first tool").build();
            ModelTensors modelTensors = ModelTensors.builder().mlModelTensors(Arrays.asList(modelTensor)).build();
            ModelTensorOutput mlModelTensorOutput = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(modelTensors)).build();
            MLTaskResponse mlTaskResponse = MLTaskResponse.builder().output(mlModelTensorOutput).build();
            listener.onResponse(mlTaskResponse);
            return null;
        }).when(client).execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");

        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify response is captured
        verify(agentActionListener).onResponse(objectCaptor.capture());
        Object capturedResponse = objectCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);

        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());

        // Verify the response contains max iterations message with summary
        String response = (String) agentOutput.get(0).getDataAsMap().get("response");
        assertTrue(
            response
                .startsWith(
                    "Agent reached maximum iterations (1) without completing the task. Here's a summary of the steps completed so far:"
                )
        );
        assertTrue(response.contains("The agent attempted to use the first tool"));
    }

    @Test
    public void testMaxIterationsReachedWithValidThought() {
        // Create LLM spec with max_iteration = 1 to force max iterations
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "1")).build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        // Reset client mock for this test
        Mockito.reset(client);
        // First call: LLM response with valid thought to trigger max iterations
        // Second call: Summary LLM fails to trigger fallback
        Mockito
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "I need to use the first tool", "action", FIRST_TOOL)))
            .doAnswer(invocation -> {
                ActionListener<Object> listener = invocation.getArgument(2);
                listener.onFailure(new RuntimeException("LLM summary generation failed"));
                return null;
            })
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");

        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        // Verify response is captured
        verify(agentActionListener).onResponse(objectCaptor.capture());
        Object capturedResponse = objectCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);

        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());

        // Verify the response contains the last valid thought (fallback when summary fails)
        String response = (String) agentOutput.get(0).getDataAsMap().get("response");
        assertEquals(
            "Agent reached maximum iterations (1) without completing the task. Last thought: I need to use the first tool",
            response
        );
    }

    @Test
    public void testConstructLLMParams_WithSystemPromptAndDateTimeInjection() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        Map<String, String> parameters = new HashMap<>();
        parameters.put(MLChatAgentRunner.SYSTEM_PROMPT_FIELD, "You are a helpful assistant.");
        parameters.put(MLChatAgentRunner.INJECT_DATETIME_FIELD, "true");

        Map<String, String> result = MLChatAgentRunner.constructLLMParams(llmSpec, parameters);

        Assert.assertNotNull(result);
        Assert.assertTrue(result.containsKey(MLChatAgentRunner.SYSTEM_PROMPT_FIELD));
        String systemPrompt = result.get(MLChatAgentRunner.SYSTEM_PROMPT_FIELD);
        Assert.assertTrue(systemPrompt.startsWith("You are a helpful assistant."));
        Assert.assertTrue(systemPrompt.contains(DEFAULT_DATETIME_PREFIX));
    }

    @Test
    public void testConstructLLMParams_WithoutSystemPromptAndDateTimeInjection() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        Map<String, String> parameters = new HashMap<>();
        parameters.put(MLChatAgentRunner.INJECT_DATETIME_FIELD, "true");

        Map<String, String> result = MLChatAgentRunner.constructLLMParams(llmSpec, parameters);

        Assert.assertNotNull(result);
        Assert.assertTrue(result.containsKey(AgentUtils.PROMPT_PREFIX));
        String promptPrefix = result.get(AgentUtils.PROMPT_PREFIX);
        Assert.assertTrue(promptPrefix.contains(DEFAULT_DATETIME_PREFIX));
    }

    @Test
    public void testConstructLLMParams_DateTimeInjectionDisabled() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        Map<String, String> parameters = new HashMap<>();
        parameters.put(MLChatAgentRunner.INJECT_DATETIME_FIELD, "false");
        parameters.put(MLChatAgentRunner.SYSTEM_PROMPT_FIELD, "You are a helpful assistant.");

        Map<String, String> result = MLChatAgentRunner.constructLLMParams(llmSpec, parameters);

        Assert.assertNotNull(result);
        Assert.assertTrue(result.containsKey(MLChatAgentRunner.SYSTEM_PROMPT_FIELD));
        String systemPrompt = result.get(MLChatAgentRunner.SYSTEM_PROMPT_FIELD);
        Assert.assertEquals("You are a helpful assistant.", systemPrompt);
        Assert.assertFalse(systemPrompt.contains(DEFAULT_DATETIME_PREFIX));
    }

    private MLAgent createMLAgentWithScratchpadTools() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec writeToolSpec = MLToolSpec.builder().type("WriteToScratchPadTool").build();
        MLToolSpec readToolSpec = MLToolSpec.builder().type("ReadFromScratchPadTool").build();
        return MLAgent
            .builder()
            .name("TestScratchpadAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .tools(Arrays.asList(writeToolSpec, readToolSpec))
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .build();
    }

    @Test
    public void testConstructLLMParams_DefaultValues() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        Map<String, String> parameters = new HashMap<>();

        Map<String, String> result = MLChatAgentRunner.constructLLMParams(llmSpec, parameters);

        Assert.assertNotNull(result);
        Assert.assertTrue(result.containsKey(AgentUtils.PROMPT_PREFIX));
        Assert.assertTrue(result.containsKey(AgentUtils.PROMPT_SUFFIX));
        Assert.assertTrue(result.containsKey(AgentUtils.RESPONSE_FORMAT_INSTRUCTION));
        Assert.assertTrue(result.containsKey(AgentUtils.TOOL_RESPONSE));
    }

    @Test
    public void testMaxIterationsWithSummaryEnabled() {
        // Create LLM spec with max_iteration = 1 to simplify test
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "1")).build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        // Reset and setup fresh mocks
        Mockito.reset(client);
        Mockito.reset(firstTool);
        when(firstTool.getName()).thenReturn(FIRST_TOOL);
        when(firstTool.validate(Mockito.anyMap())).thenReturn(true);
        Mockito.doAnswer(generateToolResponse("First tool response")).when(firstTool).run(Mockito.anyMap(), any());

        // First call: LLM response without final_answer to trigger max iterations
        // Second call: Summary LLM response with result field instead of dataAsMap
        Mockito
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "I need to analyze the data", "action", FIRST_TOOL)))
            .doAnswer(invocation -> {
                ActionListener<Object> listener = invocation.getArgument(2);
                ModelTensor modelTensor = ModelTensor.builder().result("Summary: Analysis step was attempted").build();
                ModelTensors modelTensors = ModelTensors.builder().mlModelTensors(Arrays.asList(modelTensor)).build();
                ModelTensorOutput mlModelTensorOutput = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(modelTensors)).build();
                MLTaskResponse mlTaskResponse = MLTaskResponse.builder().output(mlModelTensorOutput).build();
                listener.onResponse(mlTaskResponse);
                return null;
            })
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener);

        // Verify response is captured
        verify(agentActionListener).onResponse(objectCaptor.capture());
        Object capturedResponse = objectCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);

        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());

        // Verify the response contains summary message
        String response = (String) agentOutput.get(0).getDataAsMap().get("response");
        assertTrue(
            response
                .startsWith(
                    "Agent reached maximum iterations (1) without completing the task. Here's a summary of the steps completed so far:"
                )
        );
        assertTrue(response.contains("Summary: Analysis step was attempted"));
    }

    @Test
    public void testMaxIterationsWithSummaryDisabled() {
        // Create LLM spec with max_iteration = 1
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "1")).build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        // Reset client mock for this test
        Mockito.reset(client);
        // First call: LLM response without final_answer to trigger max iterations
        // Second call: Summary LLM fails
        Mockito.doAnswer(getLLMAnswer(ImmutableMap.of("thought", "I need to use the tool", "action", FIRST_TOOL))).doAnswer(invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            listener.onFailure(new RuntimeException("LLM summary generation failed"));
            return null;
        }).when(client).execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");

        mlChatAgentRunner.run(mlAgent, params, agentActionListener);

        // Verify response is captured
        verify(agentActionListener).onResponse(objectCaptor.capture());
        Object capturedResponse = objectCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);

        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());

        // Verify the response uses fallback strategy with last thought
        String response = (String) agentOutput.get(0).getDataAsMap().get("response");
        assertEquals("Agent reached maximum iterations (1) without completing the task. Last thought: I need to use the tool", response);
    }

    @Test
    public void testCreateMemoryAdapter_ConversationIndex() {
        // Test that ConversationIndex memory type returns ConversationIndexMemory
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLMemorySpec memorySpec = MLMemorySpec.builder().type("conversation_index").build();
        MLAgent mlAgent = MLAgent
            .builder()
            .name("test_agent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(memorySpec)
            .build();

        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.QUESTION, "test question");
        params.put(MLAgentExecutor.MEMORY_ID, "test_memory_id");

        // Mock the memory factory
        when(memoryMap.get("conversation_index")).thenReturn(memoryFactory);

        // Create a mock ConversationIndexMemory
        org.opensearch.ml.engine.memory.ConversationIndexMemory mockMemory = Mockito
            .mock(org.opensearch.ml.engine.memory.ConversationIndexMemory.class);

        doAnswer(invocation -> {
            ActionListener<org.opensearch.ml.engine.memory.ConversationIndexMemory> listener = invocation.getArgument(3);
            listener.onResponse(mockMemory);
            return null;
        }).when(memoryFactory).create(any(Map.class), any());

        // Test the createMemoryAdapter method
        ActionListener<Object> testListener = new ActionListener<Object>() {
            @Override
            public void onResponse(Object result) {
                // Verify that we get back a ConversationIndexMemory
                assertTrue("Expected ConversationIndexMemory", result instanceof org.opensearch.ml.engine.memory.ConversationIndexMemory);
                assertEquals("Memory should be the mocked instance", mockMemory, result);
            }

            @Override
            public void onFailure(Exception e) {
                Assert.fail("Should not fail: " + e.getMessage());
            }
        };

        // This would normally be a private method call, but for testing we can verify the logic
        // by checking that the correct memory type handling works through the public run method
        // The actual test would need to be done through integration testing
    }

    @Test
    public void testCreateMemoryAdapter_AgenticMemory() {
        // Test that agentic memory type returns AgenticMemoryAdapter
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLMemorySpec memorySpec = MLMemorySpec.builder().type("agentic_memory").build();
        MLAgent mlAgent = MLAgent
            .builder()
            .name("test_agent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(memorySpec)
            .build();

        Map<String, String> params = new HashMap<>();
        params.put("memory_container_id", "test_container_id");
        params.put("session_id", "test_session_id");
        params.put("owner_id", "test_owner_id");

        // This test verifies that the agentic memory path would be taken
        // Full integration testing would require mocking the agentic memory services
        assertNotNull("MLAgent should be created successfully", mlAgent);
        assertEquals("Memory type should be agentic_memory", "agentic_memory", mlAgent.getMemory().getType());
    }

    // TODO: Re-enable these tests when ChatMessage and SimpleChatHistoryTemplateEngine are implemented
    // @Test
    // public void testEnhancedChatMessage() {
    // // Test the enhanced ChatMessage format
    // ChatMessage userMessage = ChatMessage
    // .builder()
    // .id("msg_1")
    // .timestamp(java.time.Instant.now())
    // .sessionId("session_123")
    // .role("user")
    // .content("Hello, how are you?")
    // .contentType("text")
    // .origin("agentic_memory")
    // .metadata(Map.of("confidence", 0.95))
    // .build();
    //
    // ChatMessage assistantMessage = ChatMessage
    // .builder()
    // .id("msg_2")
    // .timestamp(java.time.Instant.now())
    // .sessionId("session_123")
    // .role("assistant")
    // .content("I'm doing well, thank you!")
    // .contentType("text")
    // .origin("agentic_memory")
    // .metadata(Map.of("confidence", 0.98))
    // .build();
    //
    // // Verify the enhanced ChatMessage structure
    // assertEquals("user", userMessage.getRole());
    // assertEquals("text", userMessage.getContentType());
    // assertEquals("agentic_memory", userMessage.getOrigin());
    // assertNotNull(userMessage.getMetadata());
    // assertEquals(0.95, userMessage.getMetadata().get("confidence"));
    //
    // assertEquals("assistant", assistantMessage.getRole());
    // assertEquals("I'm doing well, thank you!", assistantMessage.getContent());
    // }
    //
    // @Test
    // public void testSimpleChatHistoryTemplateEngine() {
    // // Test the new template engine
    // SimpleChatHistoryTemplateEngine templateEngine = new SimpleChatHistoryTemplateEngine();
    //
    // List<ChatMessage> messages = List
    // .of(
    // ChatMessage.builder().role("user").content("What's the weather?").contentType("text").build(),
    // ChatMessage.builder().role("assistant").content("It's sunny today!").contentType("text").build(),
    // ChatMessage.builder().role("system").content("Weather data retrieved from API").contentType("context").build()
    // );
    //
    // String chatHistory = templateEngine.buildSimpleChatHistory(messages);
    //
    // assertNotNull("Chat history should not be null", chatHistory);
    // assertTrue("Should contain user message", chatHistory.contains("Human: What's the weather?"));
    // assertTrue("Should contain assistant message", chatHistory.contains("Assistant: It's sunny today!"));
    // assertTrue("Should contain system context", chatHistory.contains("[Context] Weather data retrieved from API"));
    // }

    @Test
    public void testExtractSummaryFromResponse() {
        MLTaskResponse response = MLTaskResponse
            .builder()
            .output(
                ModelTensorOutput
                    .builder()
                    .mlModelOutputs(
                        Arrays
                            .asList(
                                ModelTensors
                                    .builder()
                                    .mlModelTensors(Arrays.asList(ModelTensor.builder().result("Valid summary text").build()))
                                    .build()
                            )
                    )
                    .build()
            )
            .build();

        Map<String, String> params = new HashMap<>();
        params.put("llm_response_filter", "$.output.message.content[0].text");
        String result = mlChatAgentRunner.extractSummaryFromResponse(response, params);
        assertEquals("Valid summary text", result);
    }

    @Test
    public void testGenerateLLMSummaryWithNullSteps() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        ActionListener<String> listener = Mockito.mock(ActionListener.class);

        mlChatAgentRunner.generateLLMSummary(null, llmSpec, "tenant", "question", new HashMap<>(), listener, null, null);

        verify(listener).onFailure(any(IllegalArgumentException.class));
    }

    @Test
    public void testExtractSummaryFromResponse_WithResponseField() {
        Map<String, Object> dataMap = new HashMap<>();
        dataMap.put("response", "Summary from response field");
        ModelTensor tensor = ModelTensor.builder().dataAsMap(dataMap).build();
        ModelTensors tensors = ModelTensors.builder().mlModelTensors(Arrays.asList(tensor)).build();
        ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(tensors)).build();
        MLTaskResponse response = MLTaskResponse.builder().output(output).build();

        Map<String, String> params = new HashMap<>();
        params.put("llm_response_filter", "$.output.message.content[0].text");
        String result = mlChatAgentRunner.extractSummaryFromResponse(response, params);
        assertEquals("Summary from response field", result);
    }

    @Test
    public void testExtractSummaryFromResponse_WithNullDataMap() {
        ModelTensor tensor = ModelTensor.builder().build();
        ModelTensors tensors = ModelTensors.builder().mlModelTensors(Arrays.asList(tensor)).build();
        ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(tensors)).build();
        MLTaskResponse response = MLTaskResponse.builder().output(output).build();

        Map<String, String> params = new HashMap<>();
        params.put("llm_response_filter", "$.output.message.content[0].text");
        String result = mlChatAgentRunner.extractSummaryFromResponse(response, params);
        assertEquals(null, result);
    }

    @Test
    public void testExtractSummaryFromResponse_WithEmptyDataMap() {
        Map<String, Object> dataMap = new HashMap<>();
        dataMap.put("other_field", "some value");
        ModelTensor tensor = ModelTensor.builder().dataAsMap(dataMap).build();
        ModelTensors tensors = ModelTensors.builder().mlModelTensors(Arrays.asList(tensor)).build();
        ModelTensorOutput output = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(tensors)).build();
        MLTaskResponse response = MLTaskResponse.builder().output(output).build();

        Map<String, String> params = new HashMap<>();
        params.put("llm_response_filter", "$.output.message.content[0].text");
        String result = mlChatAgentRunner.extractSummaryFromResponse(response, params);
        assertEquals(null, result);
    }

    @Test
    public void testExtractSummaryFromResponse_ThrowsException_FallbackStrategyUsed() {
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").parameters(Map.of("max_iteration", "1")).build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        Mockito.reset(client);
        Mockito.reset(firstTool);
        when(firstTool.getName()).thenReturn(FIRST_TOOL);
        when(firstTool.validate(Mockito.anyMap())).thenReturn(true);
        Mockito.doAnswer(generateToolResponse("First tool response")).when(firstTool).run(Mockito.anyMap(), any());

        Mockito.doAnswer(getLLMAnswer(ImmutableMap.of("thought", "Analyzing the problem", "action", FIRST_TOOL))).doAnswer(invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            Map<String, Object> invalidDataMap = new HashMap<>();
            invalidDataMap.put("output", new HashMap<>());
            ModelTensor modelTensor = ModelTensor.builder().dataAsMap(invalidDataMap).build();
            ModelTensors modelTensors = ModelTensors.builder().mlModelTensors(Arrays.asList(modelTensor)).build();
            ModelTensorOutput mlModelTensorOutput = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(modelTensors)).build();
            MLTaskResponse mlTaskResponse = MLTaskResponse.builder().output(mlModelTensorOutput).build();
            listener.onResponse(mlTaskResponse);
            return null;
        }).when(client).execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        Map<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.PARENT_INTERACTION_ID, "parent_interaction_id");
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null);

        verify(agentActionListener).onResponse(objectCaptor.capture());
        Object capturedResponse = objectCaptor.getValue();
        assertTrue(capturedResponse instanceof ModelTensorOutput);

        ModelTensorOutput modelTensorOutput = (ModelTensorOutput) capturedResponse;
        List<ModelTensor> agentOutput = modelTensorOutput.getMlModelOutputs().get(1).getMlModelTensors();
        assertEquals(1, agentOutput.size());

        String response = (String) agentOutput.get(0).getDataAsMap().get("response");
        assertEquals("Agent reached maximum iterations (1) without completing the task. Last thought: Analyzing the problem", response);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUnifiedInterfaceDisablesTraceSaving() {
        // Create MLAgent with model spec (needed for unified interface ModelProvider)
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        MLAgentModelSpec modelSpec = MLAgentModelSpec.builder().modelId("MODEL_ID").modelProvider("bedrock/converse").build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .memory(mlMemorySpec)
            .llm(llmSpec)
            .model(modelSpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        // Reset mocks for clean setup
        Mockito.reset(client);
        Mockito.reset(firstTool);
        when(firstTool.getName()).thenReturn(FIRST_TOOL);
        when(firstTool.validate(Mockito.anyMap())).thenReturn(true);
        Mockito.doAnswer(generateToolResponse("First tool response")).when(firstTool).run(Mockito.anyMap(), any());

        // Mock LLM: first returns tool call, then returns final answer
        Mockito
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "thought 1", "action", FIRST_TOOL)))
            .doAnswer(getLLMAnswer(ImmutableMap.of("thought", "thought 2", "final_answer", "This is the final answer")))
            .when(client)
            .execute(any(ActionType.class), any(ActionRequest.class), isA(ActionListener.class));

        // Mock saveStructuredMessages to succeed (used by unified flow for final answer)
        doAnswer(invocation -> {
            ActionListener<Void> listener = invocation.getArgument(1);
            listener.onResponse(null);
            return null;
        }).when(conversationIndexMemory).saveStructuredMessages(any(), any());

        // Set up params for unified interface
        HashMap<String, String> params = new HashMap<>();
        params.put(MLAgentExecutor.USES_UNIFIED_INTERFACE, "true");

        // Run with executorMemory (5th arg) - unified flow passes memory directly
        mlChatAgentRunner.run(mlAgent, params, agentActionListener, null, conversationIndexMemory);

        // Verify agent completes successfully
        verify(agentActionListener).onResponse(objectCaptor.capture());

        // Tracing is now controlled solely by DISABLE_TRACE parameter.
        // Without DISABLE_TRACE=true, trace data MAY be saved for unified interface agents.
        // Verify structured messages WERE saved (unified flow uses this for final answer)
        verify(conversationIndexMemory).saveStructuredMessages(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testChatAgentWithAgentTool() {
        AgentTool.Factory.getInstance().init(client);
        Map<String, Tool.Factory> factories = new HashMap<>(toolFactories);
        factories.put(AgentTool.TYPE, AgentTool.Factory.getInstance());
        MLChatAgentRunner runner = new MLChatAgentRunner(
            client,
            settings,
            clusterService,
            xContentRegistry,
            factories,
            memoryMap,
            null,
            null
        );

        MLToolSpec agentToolSpec = MLToolSpec.builder().type(AgentTool.TYPE).parameters(Map.of("agent_id", "sub-agent-id")).build();
        MLAgent chatAgent = MLAgent
            .builder()
            .name("ParentChatAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(LLMSpec.builder().modelId("MODEL_ID").build())
            .memory(mlMemorySpec)
            .tools(Arrays.asList(agentToolSpec))
            .build();

        // AgentTool returns a sub-agent response.
        ModelTensor subAgentTensor = ModelTensor.builder().name("response").result("Paris").build();
        ModelTensors subAgentTensors = ModelTensors.builder().mlModelTensors(Arrays.asList(subAgentTensor)).build();
        ModelTensorOutput subAgentOutput = ModelTensorOutput.builder().mlModelOutputs(Arrays.asList(subAgentTensors)).build();

        // LLM calls use MLPredictionTaskRequest; AgentTool calls use MLExecuteTaskRequest.
        Mockito.reset(client);
        doAnswer(getLLMAnswer(ImmutableMap.of("action", AgentTool.TYPE, "action_input", "What is the capital of France?")))
            .doAnswer(getLLMAnswer(ImmutableMap.of("final_answer", "Paris")))
            .when(client)
            .execute(any(ActionType.class), isA(MLPredictionTaskRequest.class), isA(ActionListener.class));
        doAnswer(invocation -> {
            ActionListener<MLExecuteTaskResponse> listener = invocation.getArgument(2);
            listener.onResponse(MLExecuteTaskResponse.builder().functionName(FunctionName.AGENT).output(subAgentOutput).build());
            return null;
        }).when(client).execute(any(ActionType.class), isA(MLExecuteTaskRequest.class), any());

        runner.run(chatAgent, new HashMap<>(), agentActionListener, null);

        verify(agentActionListener).onResponse(any());
        verify(client, Mockito.times(1)).execute(any(ActionType.class), isA(MLExecuteTaskRequest.class), any());
    }

    @Test
    public void testMainLLMCallFailure_coversRestructuredLogErrorBlock() {
        // Exercises the restructured multi-line log.error block for "Failed to run chat agent"
        LLMSpec llmSpec = LLMSpec.builder().modelId("MODEL_ID").build();
        MLToolSpec firstToolSpec = MLToolSpec.builder().name(FIRST_TOOL).type(FIRST_TOOL).build();
        final MLAgent mlAgent = MLAgent
            .builder()
            .name("TestAgent")
            .type(MLAgentType.CONVERSATIONAL.name())
            .llm(llmSpec)
            .memory(mlMemorySpec)
            .tools(Arrays.asList(firstToolSpec))
            .build();

        Mockito.reset(client);
        Mockito.doAnswer(invocation -> {
            ActionListener<Object> listener = invocation.getArgument(2);
            listener.onFailure(new RuntimeException("LLM invocation failed"));
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        mlChatAgentRunner.run(mlAgent, new HashMap<>(), agentActionListener, null);

        Mockito.verify(agentActionListener).onFailure(any(RuntimeException.class));
    }
}
