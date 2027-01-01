/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.memory.action.conversation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.INTERACTIONS_ADDITIONAL_INFO_FIELD;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.INTERACTIONS_RESPONSE_FIELD;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.ML_COMMONS_MEMORY_FEATURE_DISABLED_MESSAGE;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.index.Index;
import org.opensearch.core.index.shard.ShardId;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.memory.MemoryTestUtil;
import org.opensearch.ml.memory.index.OpenSearchConversationalMemoryHandler;
import org.opensearch.tasks.Task;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

public class UpdateInteractionTransportActionTests extends OpenSearchTestCase {
    private UpdateInteractionTransportAction updateInteractionTransportAction;
    @Mock
    private Client client;

    @Mock
    private ThreadPool threadPool;

    @Mock
    private TransportService transportService;

    @Mock
    private ActionFilters actionFilters;

    @Mock
    private Task task;

    @Mock
    private UpdateInteractionRequest updateRequest;

    @Mock
    private UpdateResponse updateResponse;

    @Mock
    ActionListener<UpdateResponse> actionListener;

    @Mock
    OpenSearchConversationalMemoryHandler cmHandler;

    @Mock
    ClusterService clusterService;

    ThreadContext threadContext;

    private ShardId shardId;

    @Before
    public void setup() throws IOException {
        MockitoAnnotations.openMocks(this);
        this.clusterService = Mockito.mock(ClusterService.class);
        Settings settings = Settings.builder().put(MLCommonsSettings.ML_COMMONS_MEMORY_FEATURE_ENABLED.getKey(), true).build();

        threadContext = new ThreadContext(settings);
        this.threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(this.clusterService.getSettings()).thenReturn(settings);
        when(this.clusterService.getClusterSettings())
            .thenReturn(new ClusterSettings(settings, Set.of(MLCommonsSettings.ML_COMMONS_MEMORY_FEATURE_ENABLED)));
        String interactionId = "test_interaction_id";
        Map<String, Object> updateContent = new HashMap<>();
        updateContent.put(INTERACTIONS_ADDITIONAL_INFO_FIELD, Map.of("feedback", "thumbs up!"));
        updateContent.put(INTERACTIONS_RESPONSE_FIELD, "response");
        when(updateRequest.getInteractionId()).thenReturn(interactionId);
        when(updateRequest.getUpdateContent()).thenReturn(updateContent);
        shardId = new ShardId(new Index("indexName", "uuid"), 1);
        updateResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.UPDATED);

        updateInteractionTransportAction = new UpdateInteractionTransportAction(
            transportService,
            actionFilters,
            client,
            cmHandler,
            clusterService
        );
    }

    public void test_execute_Success() {
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateResponse);
            return null;
        }).when(cmHandler).updateInteraction(any(String.class), any(Map.class), isA(ActionListener.class));

        updateInteractionTransportAction.doExecute(task, updateRequest, actionListener);

        ArgumentCaptor<Map<String, Object>> updateContentCaptor = ArgumentCaptor.forClass(Map.class);
        verify(cmHandler).updateInteraction(any(String.class), updateContentCaptor.capture(), isA(ActionListener.class));
        Map<String, Object> capturedUpdateContent = updateContentCaptor.getValue();
        assertTrue(capturedUpdateContent.containsKey("updated_time"));
        verify(actionListener).onResponse(updateResponse);
    }

    public void test_execute_UpdateFailure() {
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(2);
            listener.onFailure(new RuntimeException("Error in Update Request"));
            return null;
        }).when(cmHandler).updateInteraction(any(String.class), any(Map.class), isA(ActionListener.class));

        updateInteractionTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(RuntimeException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Error in Update Request", argumentCaptor.getValue().getMessage());
    }

    public void test_execute_UpdateWrongStatus() {
        UpdateResponse updateResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.CREATED);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateResponse);
            return null;
        }).when(cmHandler).updateInteraction(any(String.class), any(Map.class), isA(ActionListener.class));

        updateInteractionTransportAction.doExecute(task, updateRequest, actionListener);
        verify(actionListener).onResponse(updateResponse);
    }

    public void test_execute_ThrowException() {
        doThrow(new RuntimeException("Error in Update Request"))
            .when(cmHandler)
            .updateInteraction(any(String.class), any(Map.class), isA(ActionListener.class));

        updateInteractionTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(RuntimeException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Error in Update Request", argumentCaptor.getValue().getMessage());
    }

    public void test_execute_FeatureDisabled_ThenForbidden() {
        updateInteractionTransportAction = new UpdateInteractionTransportAction(
            transportService,
            actionFilters,
            client,
            cmHandler,
            MemoryTestUtil.clusterServiceWithMemoryFeatureDisabled()
        );
        updateInteractionTransportAction.doExecute(task, updateRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(ML_COMMONS_MEMORY_FEATURE_DISABLED_MESSAGE, argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.FORBIDDEN, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
        verify(cmHandler, never()).updateInteraction(any(), any(), any());
    }
}
