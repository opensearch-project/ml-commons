/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.agents;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.opensearch.ml.common.CommonValue.ML_AGENT_INDEX;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.index.shard.ShardId;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.engine.VersionConflictEngineException;
import org.opensearch.index.get.GetResult;
import org.opensearch.ml.common.MLAgentType;
import org.opensearch.ml.common.agent.LLMSpec;
import org.opensearch.ml.common.agent.MLAgent;
import org.opensearch.ml.common.agent.MLMemorySpec;
import org.opensearch.ml.common.agent.MLToolSelectionConfig;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.agent.MLAgentUpdateInput;
import org.opensearch.ml.common.transport.agent.MLAgentUpdateRequest;
import org.opensearch.remote.metadata.client.PutDataObjectResponse;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.tasks.Task;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

public class UpdateAgentTransportActionTests {

    @Mock
    private Client client;

    SdkClient sdkClient;

    @Mock
    ThreadPool threadPool;

    @Mock
    private NamedXContentRegistry xContentRegistry;

    @Mock
    private TransportService transportService;

    @Mock
    ClusterService clusterService;

    @Mock
    private Task task;

    @Mock
    private ActionListener<UpdateResponse> actionListener;

    IndexResponse indexResponse;

    @Mock
    private ActionFilters actionFilters;

    private UpdateAgentTransportAction updateAgentTransportAction;

    ThreadContext threadContext;

    @Mock
    private MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        sdkClient = SdkClientFactory.createSdkClient(client, NamedXContentRegistry.EMPTY, Collections.emptyMap());
        updateAgentTransportAction = spy(
            new UpdateAgentTransportAction(
                transportService,
                actionFilters,
                client,
                sdkClient,
                xContentRegistry,
                clusterService,
                mlFeatureEnabledSetting
            )
        );
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(clusterService.getSettings()).thenReturn(settings);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        // Overwriting an existing document returns UPDATED (created = false).
        indexResponse = new IndexResponse(new ShardId(ML_AGENT_INDEX, "_na_", 0), "test_agent_id", 1, 0, 2, false);
    }

    @Test
    public void testConstructor() {
        assertEquals(updateAgentTransportAction.client, client);
        assertEquals(updateAgentTransportAction.xContentRegistry, xContentRegistry);
    }

    @Test
    public void testDoExecute_Success() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .name("agent")
            .description("description")
            .llmModelId("model_id")
            .llmParameters(new HashMap<>())
            .build();

        GetResponse getResponse = prepareMLAgentGetResponse(agentId, false, "test_tenant_id");

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(DocWriteResponse.Result.UPDATED, argumentCaptor.getValue().getResult());
    }

    @Test
    public void testDoExecute_ToolSelectionOnANonV2AgentIsRejected() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .toolSelection(MLToolSelectionConfig.builder().enabled(true).build())
            .build();
        // The stored agent is a conversational (V1) agent, which never reads tool_selection.
        GetResponse getResponse = prepareMLAgentGetResponse(agentId, false, "test_tenant_id");

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertTrue(argumentCaptor.getValue() instanceof IllegalArgumentException);
        assertTrue(argumentCaptor.getValue().getMessage().contains("tool_selection is only supported for V2 agents"));
        verify(client, never()).update(any(), any());
        verify(client, never()).index(any(), any());
    }

    @Test
    public void testDoExecute_GetFailure() {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .name("agent")
            .description("description")
            .llmModelId("model_id")
            .llmParameters(new HashMap<>())
            .build();

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onFailure(new Exception());
            return null;
        }).when(client).get(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to get data object from index .plugins-ml-agent", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testDoExecute_UpdateFailure() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .name("agent")
            .description("description")
            .llmModelId("model_id")
            .llmParameters(new HashMap<>())
            .build();

        GetResponse getResponse = prepareMLAgentGetResponse(agentId, false, null);

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new Exception());
            return null;
        }).when(client).index(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to put data object in index .plugins-ml-agent", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testDoExecute_HiddenAgentSuperAdmin() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .name("updated_agent")
            .description("updated description")
            .llmModelId("model_id")
            .llmParameters(new HashMap<>())
            .build();

        GetResponse getResponse = prepareMLAgentGetResponse(agentId, true, null);

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(DocWriteResponse.Result.UPDATED, argumentCaptor.getValue().getResult());
    }

    @Test
    public void testDoExecute_HiddenAgentNonSuperAdmin() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .name("updated_agent")
            .description("updated description")
            .llmModelId("model_id")
            .llmParameters(new HashMap<>())
            .build();

        GetResponse getResponse = prepareMLAgentGetResponse(agentId, true, null);

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doReturn(false).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(RestStatus.FORBIDDEN, argumentCaptor.getValue().status());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDoExecute_WritesFullAgentGatedOnRead() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .parameters(Map.of("keep_me", "3"))
            .memorySessionId("new_session")
            .build();

        MLAgent storedAgent = MLAgent
            .builder()
            .name("test")
            .type(MLAgentType.CONVERSATIONAL.name())
            .description("test description")
            .llm(LLMSpec.builder().modelId("model_id").parameters(new HashMap<>()).build())
            .parameters(Map.of("keep_me", "1", "remove_me", "2"))
            .memory(MLMemorySpec.builder().type("conversation_index").sessionId("old_session").memoryContainerId("container_id").build())
            .appType("rag")
            .contextManagementName("my_template")
            .isHidden(false)
            .createdTime(Instant.ofEpochMilli(1000))
            .build();
        BytesReference source = BytesReference.bytes(storedAgent.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS));
        GetResponse getResponse = new GetResponse(new GetResult(ML_AGENT_INDEX, agentId, 7L, 3L, 4L, true, source, null, null));

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<IndexRequest> requestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(requestCaptor.capture(), any());
        verify(client, never()).update(any(), any());
        IndexRequest indexRequest = requestCaptor.getValue();
        assertEquals(agentId, indexRequest.id());
        assertEquals(7L, indexRequest.ifSeqNo());
        assertEquals(3L, indexRequest.ifPrimaryTerm());

        Map<String, Object> written = indexRequest.sourceAsMap();
        assertEquals(Map.of("keep_me", "3"), written.get("parameters"));
        Map<String, Object> memory = (Map<String, Object>) written.get("memory");
        assertEquals("new_session", memory.get("session_id"));
        assertEquals("container_id", memory.get("memory_container_id"));
        assertEquals("rag", written.get("app_type"));
        assertEquals("my_template", written.get("context_management_name"));
        assertEquals("test description", written.get("description"));
        assertEquals(1000L, ((Number) written.get("created_time")).longValue());

        ArgumentCaptor<UpdateResponse> responseCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(responseCaptor.capture());
        assertEquals(DocWriteResponse.Result.UPDATED, responseCaptor.getValue().getResult());
        assertEquals(agentId, responseCaptor.getValue().getId());
    }

    @Test
    public void testDoExecute_ConcurrentUpdateReturnsConflict() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput.builder().agentId(agentId).name("agent").build();
        GetResponse getResponse = prepareMLAgentGetResponse(agentId, false, null);

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new VersionConflictEngineException(new ShardId(ML_AGENT_INDEX, "_na_", 0), agentId, "version conflict"));
            return null;
        }).when(client).index(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(RestStatus.CONFLICT, argumentCaptor.getValue().status());
        assertEquals("Agent test_agent_id was updated concurrently. Retry the update.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testDoExecute_NullIndexResponse() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput.builder().agentId(agentId).name("agent").build();
        GetResponse getResponse = prepareMLAgentGetResponse(agentId, false, null);

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        SdkClient mockSdkClient = mock(SdkClient.class);
        when(mockSdkClient.getDataObjectAsync(any())).thenAnswer(invocation -> sdkClient.getDataObjectAsync(invocation.getArgument(0)));
        when(mockSdkClient.putDataObjectAsync(any()))
            .thenReturn(CompletableFuture.completedFuture(PutDataObjectResponse.builder().id(agentId).build()));
        UpdateAgentTransportAction action = spy(
            new UpdateAgentTransportAction(
                transportService,
                actionFilters,
                client,
                mockSdkClient,
                xContentRegistry,
                clusterService,
                mlFeatureEnabledSetting
            )
        );
        doReturn(true).when(action).isSuperAdminUserWrapper(clusterService, client);

        action.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, argumentCaptor.getValue().status());
        assertEquals("Failed to update agent test_agent_id", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testDoExecute_AddMemoryWithoutTypeReturnsBadRequest() throws IOException {
        String agentId = "test_agent_id";
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput.builder().agentId(agentId).memorySessionId("session").build();
        GetResponse getResponse = prepareMLAgentGetResponse(agentId, false, null);

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<IllegalArgumentException> argumentCaptor = ArgumentCaptor.forClass(IllegalArgumentException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("memory.type is required to add memory to an agent that has none", argumentCaptor.getValue().getMessage());
        verify(client, never()).index(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDoExecute_ResetToolSelectionFieldIsRemovedFromStoredAgent() throws IOException {
        String agentId = "test_agent_id";
        MLAgent storedAgent = MLAgent
            .builder()
            .name("test")
            .type(MLAgentType.CONVERSATIONAL_V2.name())
            .llm(LLMSpec.builder().modelId("model_id").parameters(new HashMap<>()).build())
            .toolSelection(MLToolSelectionConfig.builder().enabled(true).topK(5).embeddingModelId("old-model").build())
            .isHidden(false)
            .createdTime(Instant.ofEpochMilli(1000))
            .build();
        BytesReference source = BytesReference.bytes(storedAgent.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS));
        GetResponse getResponse = new GetResponse(new GetResult(ML_AGENT_INDEX, agentId, 7L, 3L, 4L, true, source, null, null));
        // {"tool_selection": {"embedding_model_id": null}} resets that field to its default.
        MLAgentUpdateInput mlAgentUpdateInput = MLAgentUpdateInput
            .builder()
            .agentId(agentId)
            .toolSelectionResets(Set.of(MLToolSelectionConfig.EMBEDDING_MODEL_ID_FIELD))
            .build();

        MLAgentUpdateRequest updateRequest = mock(MLAgentUpdateRequest.class);
        when(updateRequest.getMlAgentUpdateInput()).thenReturn(mlAgentUpdateInput);
        doReturn(true).when(updateAgentTransportAction).isSuperAdminUserWrapper(clusterService, client);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        updateAgentTransportAction.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<IndexRequest> requestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(requestCaptor.capture(), any());
        Map<String, Object> toolSelection = (Map<String, Object>) requestCaptor.getValue().sourceAsMap().get("tool_selection");
        assertEquals(Boolean.TRUE, toolSelection.get("enabled"));
        assertEquals(5, toolSelection.get("top_k"));
        assertFalse(toolSelection.containsKey("embedding_model_id"));
        verify(actionListener).onResponse(any(UpdateResponse.class));
    }

    private GetResponse prepareMLAgentGetResponse(String agentId, boolean isHidden, String tenantId) throws IOException {
        MLAgent mlAgent = MLAgent
            .builder()
            .name("test")
            .type(MLAgentType.CONVERSATIONAL.name())
            .description("test description")
            .llm(LLMSpec.builder().modelId("model_id").parameters(new HashMap<>()).build())
            .isHidden(isHidden)
            .tenantId(tenantId)
            .createdTime(Instant.now())
            .build();

        XContentBuilder content = mlAgent.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult("indexName", agentId, 111L, 111L, 111L, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }
}
