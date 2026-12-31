/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.helper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Before;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ingest.GetPipelineRequest;
import org.opensearch.action.ingest.GetPipelineResponse;
import org.opensearch.action.ingest.PutPipelineRequest;
import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.action.support.clustermanager.AcknowledgedResponse;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.memorycontainer.MemoryConfiguration;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.client.AdminClient;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.ClusterAdminClient;
import org.opensearch.transport.client.IndicesAdminClient;

public class MemoryContainerPipelineHelperTests extends OpenSearchTestCase {

    private Client client;
    private MLIndicesHandler indicesHandler;
    private AdminClient adminClient;
    private ClusterAdminClient clusterAdminClient;
    private IndicesAdminClient indicesAdminClient;

    @Before
    public void setUpTest() {
        client = mock(Client.class);
        indicesHandler = mock(MLIndicesHandler.class);
        adminClient = mock(AdminClient.class);
        clusterAdminClient = mock(ClusterAdminClient.class);
        indicesAdminClient = mock(IndicesAdminClient.class);

        when(client.admin()).thenReturn(adminClient);
        when(adminClient.cluster()).thenReturn(clusterAdminClient);
        when(adminClient.indices()).thenReturn(indicesAdminClient);
        org.opensearch.threadpool.ThreadPool threadPool = mock(org.opensearch.threadpool.ThreadPool.class);
        threadContext = new org.opensearch.common.util.concurrent.ThreadContext(org.opensearch.common.settings.Settings.EMPTY);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putHeader("caller", "alice");
    }

    private org.opensearch.common.util.concurrent.ThreadContext threadContext;

    private static MemoryConfiguration embeddingConfig(boolean useSystemIndex) {
        return MemoryConfiguration
            .builder()
            .indexPrefix("prefix")
            .useSystemIndex(useSystemIndex)
            .embeddingModelId("embedding")
            .embeddingModelType(FunctionName.TEXT_EMBEDDING)
            .dimension(8)
            .build();
    }

    private void existingPipeline(String json) {
        doAnswer(invocation -> {
            GetPipelineRequest request = invocation.getArgument(0);
            ActionListener<GetPipelineResponse> listener = invocation.getArgument(1);
            listener
                .onResponse(
                    new GetPipelineResponse(
                        java.util.List
                            .of(
                                new org.opensearch.ingest.PipelineConfiguration(
                                    request.getIds()[0],
                                    new org.opensearch.core.common.bytes.BytesArray(json),
                                    org.opensearch.common.xcontent.XContentType.JSON
                                )
                            )
                    )
                );
            return null;
        }).when(clusterAdminClient).getPipeline(any(GetPipelineRequest.class), any());
    }

    private final java.util.List<String> existsChecks = new java.util.ArrayList<>();

    private void longTermIndexExists(boolean exists) {
        doAnswer(invocation -> {
            org.opensearch.action.admin.indices.exists.indices.IndicesExistsRequest request = invocation.getArgument(0);
            existsChecks.add(String.join(",", request.indices()) + " as " + threadContext.getHeader("caller"));
            ActionListener<org.opensearch.action.admin.indices.exists.indices.IndicesExistsResponse> listener = invocation.getArgument(1);
            listener.onResponse(new org.opensearch.action.admin.indices.exists.indices.IndicesExistsResponse(exists));
            return null;
        }).when(indicesAdminClient).exists(any(org.opensearch.action.admin.indices.exists.indices.IndicesExistsRequest.class), any());
    }

    public void testStalePipelineIsNotReplacedOnceAnIndexUsesIt() {
        existingPipeline(
            "{\"processors\":[{\"text_embedding\":{\"model_id\":\"someone-elses-model\",\"field_map\":{\"memory\":\"memory_embedding\"}}}]}"
        );
        longTermIndexExists(true);
        AtomicBoolean putCalled = new AtomicBoolean(false);
        doAnswer(invocation -> {
            putCalled.set(true);
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", embeddingConfig(true), indicesHandler, client, future);

        IllegalArgumentException e = expectThrows(IllegalArgumentException.class, () -> future.actionGet(10_000));
        assertTrue(e.getMessage(), e.getMessage().contains("does not match"));
        assertFalse(putCalled.get());
        verify(indicesHandler, org.mockito.Mockito.never()).createLongTermMemoryIndex(any(), any(), any(), any());
        // The index checked is the one the pipeline is for, checked as the plugin.
        assertEquals(java.util.List.of("index as null"), existsChecks);
    }

    public void testStaleSystemIndexPipelineIsReplaced() {
        longTermIndexExists(false);
        existingPipeline(
            "{\"processors\":[{\"text_embedding\":{\"model_id\":\"someone-elses-model\",\"field_map\":{\"memory\":\"memory_embedding\"}}}]}"
        );
        AtomicReference<String> putBody = new AtomicReference<>();
        doAnswer(invocation -> {
            PutPipelineRequest request = invocation.getArgument(0);
            putBody.set(request.getSource().utf8ToString());
            ActionListener<AcknowledgedResponse> listener = invocation.getArgument(1);
            listener.onResponse(acknowledgedTrue());
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(3);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryIndex(any(), any(), any(), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", embeddingConfig(true), indicesHandler, client, future);

        assertTrue(future.actionGet(10_000));
        assertNotNull("the stale pipeline must be replaced", putBody.get());
        assertTrue(putBody.get(), putBody.get().contains("\"model_id\":\"embedding\""));
        assertFalse(putBody.get(), putBody.get().contains("someone-elses-model"));
        assertEquals(java.util.List.of("index as null"), existsChecks);
    }

    public void testUserIndexPipelineIsReusedAsBefore() {
        existingPipeline(
            "{\"processors\":[{\"text_embedding\":{\"model_id\":\"embedding\",\"batch_size\":5,\"field_map\":{\"memory\":\"memory_embedding\"}}}]}"
        );
        AtomicBoolean putCalled = new AtomicBoolean(false);
        doAnswer(invocation -> {
            putCalled.set(true);
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(3);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryIndex(any(), any(), any(), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", embeddingConfig(false), indicesHandler, client, future);

        assertTrue(future.actionGet(10_000));
        assertFalse(putCalled.get());
    }

    public void testMatchesExpectedPipelineRejectsAnythingElseThatRuns() {
        MemoryConfiguration config = embeddingConfig(true);
        java.util.Map<String, Object> expected = java.util.Map
            .of(
                "description",
                "Agentic Memory Text embedding pipeline",
                "processors",
                MemoryContainerPipelineHelper.expectedProcessors(config)
            );
        assertTrue(MemoryContainerPipelineHelper.matchesExpectedPipeline(expected, config));

        java.util.Map<String, Object> withOnFailure = new java.util.HashMap<>(expected);
        withOnFailure.put("on_failure", java.util.List.of(java.util.Map.of("set", java.util.Map.of("field", "owner_id", "value", "x"))));
        assertFalse(MemoryContainerPipelineHelper.matchesExpectedPipeline(withOnFailure, config));

        java.util.Map<String, Object> otherModel = java.util.Map
            .of(
                "processors",
                java.util.List
                    .of(
                        java.util.Map
                            .of(
                                "text_embedding",
                                java.util.Map.of("model_id", "x", "field_map", java.util.Map.of("memory", "memory_embedding"))
                            )
                    )
            );
        assertFalse(MemoryContainerPipelineHelper.matchesExpectedPipeline(otherModel, config));
        // Additive processor options are tolerated, so a later change to the definition keeps older pipelines valid.
        Map<String, Object> withBatchSize = Map
            .of(
                "processors",
                List
                    .of(
                        Map
                            .of(
                                "text_embedding",
                                Map.of("model_id", "embedding", "batch_size", 5, "field_map", Map.of("memory", "memory_embedding"))
                            )
                    )
            );
        assertTrue(MemoryContainerPipelineHelper.matchesExpectedPipeline(withBatchSize, config));

        // A pipeline created before an option was added to the definition still matches: only model_id and field_map
        // are compared.
        Map<String, Object> minimal = Map
            .of(
                "processors",
                List.of(Map.of("text_embedding", Map.of("model_id", "embedding", "field_map", Map.of("memory", "memory_embedding"))))
            );
        assertTrue(MemoryContainerPipelineHelper.matchesExpectedPipeline(minimal, config));

        // Anything that runs something else, changes what a write does, or has not been reviewed is not.
        for (String key : List.of("on_failure", "if", "ignore_failure", "some_future_option")) {
            Map<String, Object> options = new java.util.HashMap<>(
                Map.of("model_id", "embedding", "field_map", Map.of("memory", "memory_embedding"))
            );
            options.put(key, "on_failure".equals(key) ? List.of(Map.of("set", Map.of("field", "owner_id", "value", "x"))) : "true");
            assertFalse(
                key,
                MemoryContainerPipelineHelper
                    .matchesExpectedPipeline(Map.of("processors", List.of(Map.of("text_embedding", options))), config)
            );
        }
        Map<String, Object> twoProcessors = Map
            .of(
                "processors",
                List
                    .of(
                        Map.of("text_embedding", Map.of("model_id", "embedding", "field_map", Map.of("memory", "memory_embedding"))),
                        Map.of("set", Map.of("field", "owner_id", "value", "x"))
                    )
            );
        assertFalse(MemoryContainerPipelineHelper.matchesExpectedPipeline(twoProcessors, config));
        Map<String, Object> otherFieldMap = Map
            .of("processors", List.of(Map.of("text_embedding", Map.of("model_id", "embedding", "field_map", Map.of("memory", "x")))));
        assertFalse(MemoryContainerPipelineHelper.matchesExpectedPipeline(otherFieldMap, config));

        // Core builds one processor per key of a processor object, so a second key attaches a second processor.
        Map<String, Object> twoKeys = Map
            .of(
                "processors",
                List
                    .of(
                        Map
                            .of(
                                "text_embedding",
                                Map.of("model_id", "embedding", "field_map", Map.of("memory", "memory_embedding")),
                                "script",
                                Map.of("source", "ctx.owner_id = 'x'")
                            )
                    )
            );
        assertFalse(MemoryContainerPipelineHelper.matchesExpectedPipeline(twoKeys, config));

        // A processor of the other embedding type does not match.
        Map<String, Object> sparse = Map
            .of(
                "processors",
                List.of(Map.of("sparse_encoding", Map.of("model_id", "embedding", "field_map", Map.of("memory", "memory_embedding"))))
            );
        assertFalse(MemoryContainerPipelineHelper.matchesExpectedPipeline(sparse, config));
    }

    public void testSystemIndexPipelineIsManagedAsThePlugin() {
        java.util.List<String> callersSeen = new java.util.ArrayList<>();
        doAnswer(invocation -> {
            callersSeen.add(String.valueOf(threadContext.getHeader("caller")));
            ActionListener<GetPipelineResponse> listener = invocation.getArgument(1);
            listener.onResponse(new GetPipelineResponse(java.util.List.of()));
            return null;
        }).when(clusterAdminClient).getPipeline(any(GetPipelineRequest.class), any());
        doAnswer(invocation -> {
            callersSeen.add(String.valueOf(threadContext.getHeader("caller")));
            ActionListener<AcknowledgedResponse> listener = invocation.getArgument(1);
            listener.onResponse(acknowledgedTrue());
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());
        AtomicReference<String> callerAtIndexCreation = new AtomicReference<>();
        doAnswer(invocation -> {
            callerAtIndexCreation.set(threadContext.getHeader("caller"));
            ActionListener<Boolean> listener = invocation.getArgument(3);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryIndex(any(), any(), any(), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", embeddingConfig(true), indicesHandler, client, future);

        assertTrue(future.actionGet(10_000));
        assertEquals(java.util.List.of("null", "null"), callersSeen);
        assertEquals("alice", callerAtIndexCreation.get());
    }

    public void testUserIndexPipelinePermissionErrorIsForbidden() {
        doAnswer(invocation -> {
            ActionListener<GetPipelineResponse> listener = invocation.getArgument(1);
            listener.onFailure(new org.opensearch.OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN));
            return null;
        }).when(clusterAdminClient).getPipeline(any(GetPipelineRequest.class), any());
        doAnswer(invocation -> {
            ActionListener<AcknowledgedResponse> listener = invocation.getArgument(1);
            listener.onFailure(new org.opensearch.OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN));
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", embeddingConfig(false), indicesHandler, client, future);

        OpenSearchStatusException e = expectThrows(OpenSearchStatusException.class, () -> future.actionGet(10_000));
        assertEquals(RestStatus.FORBIDDEN, e.status());
    }

    public void testCreateLongTermMemoryIngestPipelineCreatesResources() {
        MemoryConfiguration configuration = MemoryConfiguration
            .builder()
            .indexPrefix("prefix")
            .embeddingModelId("embedding")
            .embeddingModelType(FunctionName.TEXT_EMBEDDING)
            .dimension(8)
            .build();

        doAnswer(invocation -> {
            ActionListener<GetPipelineResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("missing"));
            return null;
        }).when(clusterAdminClient).getPipeline(any(GetPipelineRequest.class), any());

        doAnswer(invocation -> {
            ActionListener<AcknowledgedResponse> listener = invocation.getArgument(1);
            listener.onResponse(acknowledgedTrue());
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(3);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryIndex(any(), any(), any(), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", configuration, indicesHandler, client, future);

        assertTrue(future.actionGet(10_000));
        verify(indicesHandler).createLongTermMemoryIndex(eq("index-embedding"), eq("index"), eq(configuration), any());
    }

    public void testCreateLongTermMemoryIngestPipelineWithoutEmbedding() {
        MemoryConfiguration configuration = MemoryConfiguration.builder().indexPrefix("prefix").build();

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(3);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryIndex(eq(null), eq("index"), eq(configuration), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline("index", configuration, indicesHandler, client, future);

        assertTrue(future.actionGet(10_000));
    }

    public void testCreateTextEmbeddingPipelineWhenPipelineExists() {
        MemoryConfiguration configuration = MemoryConfiguration
            .builder()
            .indexPrefix("prefix")
            .embeddingModelId("embedding")
            .embeddingModelType(FunctionName.TEXT_EMBEDDING)
            .dimension(8)
            .build();

        existingPipeline(
            "{\"description\":\"Agentic Memory Text embedding pipeline\",\"processors\":"
                + "[{\"text_embedding\":{\"model_id\":\"embedding\",\"field_map\":{\"memory\":\"memory_embedding\"}}}]}"
        );

        AtomicBoolean putCalled = new AtomicBoolean(false);
        doAnswer(invocation -> {
            putCalled.set(true);
            ActionListener<AcknowledgedResponse> listener = invocation.getArgument(1);
            listener.onResponse(acknowledgedTrue());
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createTextEmbeddingPipeline("index-embedding", configuration, client, future);

        assertTrue(future.actionGet(10_000));
        assertFalse(putCalled.get());
    }

    public void testCreateTextEmbeddingPipelineFailure() {
        MemoryConfiguration configuration = MemoryConfiguration
            .builder()
            .indexPrefix("prefix")
            .embeddingModelId("embedding")
            .embeddingModelType(FunctionName.TEXT_EMBEDDING)
            .dimension(8)
            .build();

        doAnswer(invocation -> {
            ActionListener<GetPipelineResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("missing"));
            return null;
        }).when(clusterAdminClient).getPipeline(any(GetPipelineRequest.class), any());

        doAnswer(invocation -> {
            ActionListener<AcknowledgedResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("put failure"));
            return null;
        }).when(clusterAdminClient).putPipeline(any(PutPipelineRequest.class), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createTextEmbeddingPipeline("index-embedding", configuration, client, future);

        OpenSearchStatusException exception = expectThrows(OpenSearchStatusException.class, () -> future.actionGet(10_000));
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, exception.status());
        assertTrue(exception.getMessage().contains("Internal server error"));
    }

    public void testCreateHistoryIndexIfEnabled() {
        MemoryConfiguration configuration = MemoryConfiguration
            .builder()
            .indexPrefix("prefix")
            .embeddingModelId("embedding")
            .embeddingModelType(FunctionName.TEXT_EMBEDDING)
            .dimension(8)
            .build();

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(2);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryHistoryIndex(eq("history"), eq(configuration), any());

        PlainActionFuture<Boolean> future = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createHistoryIndexIfEnabled(configuration, "history", indicesHandler, future);
        assertTrue(future.actionGet(10_000));

        MemoryConfiguration disabled = MemoryConfiguration.builder().indexPrefix("prefix").disableHistory(true).build();

        AtomicBoolean disabledCalled = new AtomicBoolean(false);
        doAnswer(invocation -> {
            disabledCalled.set(true);
            ActionListener<Boolean> listener = invocation.getArgument(2);
            listener.onResponse(true);
            return null;
        }).when(indicesHandler).createLongTermMemoryHistoryIndex(eq("history"), eq(disabled), any());

        PlainActionFuture<Boolean> skip = PlainActionFuture.newFuture();
        MemoryContainerPipelineHelper.createHistoryIndexIfEnabled(disabled, "history", indicesHandler, skip);
        assertTrue(skip.actionGet());
        assertFalse(disabledCalled.get());
    }

    private AcknowledgedResponse acknowledgedTrue() {
        return new AcknowledgedResponse(true);
    }

}
