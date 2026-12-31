/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.helper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Before;
import org.opensearch.OpenSearchSecurityException;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.admin.indices.mapping.get.GetMappingsRequest;
import org.opensearch.action.admin.indices.mapping.get.GetMappingsResponse;
import org.opensearch.action.ingest.GetPipelineRequest;
import org.opensearch.action.ingest.GetPipelineResponse;
import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.cluster.metadata.MappingMetadata;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesArray;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ingest.PipelineConfiguration;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.memorycontainer.MemoryConfiguration;
import org.opensearch.ml.common.memorycontainer.MemoryStrategy;
import org.opensearch.ml.common.memorycontainer.MemoryStrategyType;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.AdminClient;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.ClusterAdminClient;
import org.opensearch.transport.client.IndicesAdminClient;

public class MemoryContainerSharedIndexValidatorTests extends OpenSearchTestCase {

    private static final String CALLER_HEADER = "caller";

    private Client client;
    private ClusterAdminClient clusterAdminClient;
    private IndicesAdminClient indicesAdminClient;
    private ThreadContext threadContext;

    @Before
    public void setUpTest() {
        client = mock(Client.class);
        AdminClient adminClient = mock(AdminClient.class);
        clusterAdminClient = mock(ClusterAdminClient.class);
        indicesAdminClient = mock(IndicesAdminClient.class);
        ThreadPool threadPool = mock(ThreadPool.class);
        threadContext = new ThreadContext(Settings.EMPTY);
        when(client.admin()).thenReturn(adminClient);
        when(adminClient.cluster()).thenReturn(clusterAdminClient);
        when(adminClient.indices()).thenReturn(indicesAdminClient);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putHeader(CALLER_HEADER, "alice");
    }

    private static MemoryConfiguration config(boolean useSystemIndex) {
        return MemoryConfiguration
            .builder()
            .indexPrefix("shared")
            .useSystemIndex(useSystemIndex)
            .llmId("llm")
            .embeddingModelId("embed")
            .embeddingModelType(FunctionName.TEXT_EMBEDDING)
            .dimension(8)
            .strategies(
                List
                    .of(
                        MemoryStrategy
                            .builder()
                            .id("s")
                            .enabled(true)
                            .type(MemoryStrategyType.SEMANTIC)
                            .namespace(List.of("user_id"))
                            .build()
                    )
            )
            .build();
    }

    private void indexExistsWithEmbedding(String indexName, AtomicReference<String> callerSeenByRead) {
        doAnswer(invocation -> {
            callerSeenByRead.set(threadContext.getHeader(CALLER_HEADER));
            ActionListener<GetMappingsResponse> l = invocation.getArgument(1);
            GetMappingsResponse response = mock(GetMappingsResponse.class);
            MappingMetadata metadata = new MappingMetadata(
                "_doc",
                Map.of("properties", Map.of("memory_embedding", Map.of("type", "knn_vector", "dimension", 8)))
            );
            when(response.getMappings()).thenReturn(Map.of(indexName, metadata));
            l.onResponse(response);
            return null;
        }).when(indicesAdminClient).getMappings(any(GetMappingsRequest.class), any());
    }

    private void pipelineIs(String json) {
        doAnswer(invocation -> {
            GetPipelineRequest request = invocation.getArgument(0);
            ActionListener<GetPipelineResponse> l = invocation.getArgument(1);
            l
                .onResponse(
                    new GetPipelineResponse(
                        List.of(new PipelineConfiguration(request.getIds()[0], new BytesArray(json), XContentType.JSON))
                    )
                );
            return null;
        }).when(clusterAdminClient).getPipeline(any(GetPipelineRequest.class), any());
    }

    private static final String MATCHING_PIPELINE = "{\"description\":\"Agentic Memory Text embedding pipeline\",\"processors\":"
        + "[{\"text_embedding\":{\"model_id\":\"embed\",\"field_map\":{\"memory\":\"memory_embedding\"}}}]}";

    public void testSystemIndexIsReadAsThePluginAndCallerContextIsRestored() {
        MemoryConfiguration config = config(true);
        AtomicReference<String> callerSeenByRead = new AtomicReference<>("unset");
        indexExistsWithEmbedding(config.getLongMemoryIndexName(), callerSeenByRead);
        pipelineIs(MATCHING_PIPELINE);
        AtomicReference<String> callerSeenByListener = new AtomicReference<>();

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator
            .validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, ActionListener.wrap(r -> {
                callerSeenByListener.set(threadContext.getHeader(CALLER_HEADER));
                future.onResponse(r);
            }, future::onFailure));

        assertTrue(future.actionGet(10_000).isIndexExists());
        assertNull("the plugin-managed index must be read without the caller's identity", callerSeenByRead.get());
        assertEquals("alice", callerSeenByListener.get());
    }

    public void testUserIndexIsReadAsTheCaller() {
        MemoryConfiguration config = config(false);
        AtomicReference<String> callerSeenByRead = new AtomicReference<>("unset");
        indexExistsWithEmbedding(config.getLongMemoryIndexName(), callerSeenByRead);
        pipelineIs(MATCHING_PIPELINE);

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator.validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, future);

        assertTrue(future.actionGet(10_000).isIndexExists());
        assertEquals("alice", callerSeenByRead.get());
    }

    public void testCallerPermissionErrorIsReportedAsForbidden() {
        MemoryConfiguration config = config(false);
        doAnswer(invocation -> {
            ActionListener<GetMappingsResponse> l = invocation.getArgument(1);
            l.onFailure(new OpenSearchSecurityException("no permissions for [indices:admin/mappings/get]", RestStatus.FORBIDDEN));
            return null;
        }).when(indicesAdminClient).getMappings(any(GetMappingsRequest.class), any());

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator.validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, future);

        OpenSearchStatusException e = expectThrows(OpenSearchStatusException.class, () -> future.actionGet(10_000));
        assertEquals(RestStatus.FORBIDDEN, e.status());
    }

    public void testIndexNotFoundFromAnotherNodeMeansNoIndex() {
        MemoryConfiguration config = config(true);
        doAnswer(invocation -> {
            ActionListener<GetMappingsResponse> l = invocation.getArgument(1);
            l
                .onFailure(
                    new org.opensearch.transport.RemoteTransportException(
                        "forwarded",
                        new org.opensearch.index.IndexNotFoundException(config.getLongMemoryIndexName())
                    )
                );
            return null;
        }).when(indicesAdminClient).getMappings(any(GetMappingsRequest.class), any());

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator.validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, future);

        assertFalse(future.actionGet(10_000).isIndexExists());
    }

    public void testExistingPipelineWithOnFailureIsRejected() {
        MemoryConfiguration config = config(true);
        indexExistsWithEmbedding(config.getLongMemoryIndexName(), new AtomicReference<>());
        pipelineIs(
            "{\"processors\":[{\"text_embedding\":{\"model_id\":\"embed\",\"field_map\":{\"memory\":\"memory_embedding\"}}}],"
                + "\"on_failure\":[{\"set\":{\"field\":\"owner_id\",\"value\":\"x\"}}]}"
        );

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator.validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, future);

        IllegalArgumentException e = expectThrows(IllegalArgumentException.class, () -> future.actionGet(10_000));
        assertTrue(e.getMessage(), e.getMessage().contains("does not match"));
    }

    public void testUserIndexPipelineWithExtraProcessorIsAcceptedAsBefore() {
        MemoryConfiguration config = config(false);
        indexExistsWithEmbedding(config.getLongMemoryIndexName(), new AtomicReference<>());
        pipelineIs(
            "{\"processors\":[{\"text_embedding\":{\"model_id\":\"embed\",\"field_map\":{\"memory\":\"memory_embedding\"}}},"
                + "{\"set\":{\"field\":\"tag\",\"value\":\"x\"}}]}"
        );

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator.validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, future);

        assertTrue(future.actionGet(10_000).isCompatible());
    }

    public void testExistingPipelineWithExtraProcessorIsRejected() {
        MemoryConfiguration config = config(true);
        indexExistsWithEmbedding(config.getLongMemoryIndexName(), new AtomicReference<>());
        pipelineIs(
            "{\"processors\":[{\"text_embedding\":{\"model_id\":\"embed\",\"field_map\":{\"memory\":\"memory_embedding\"}}},"
                + "{\"text_embedding\":{\"model_id\":\"someone-elses-model\",\"field_map\":{\"memory\":\"other\"}}}]}"
        );

        PlainActionFuture<MemoryContainerSharedIndexValidator.ValidationResult> future = PlainActionFuture.newFuture();
        MemoryContainerSharedIndexValidator.validateSharedIndexCompatibility(config, config.getLongMemoryIndexName(), client, future);

        IllegalArgumentException e = expectThrows(IllegalArgumentException.class, () -> future.actionGet(10_000));
        assertTrue(e.getMessage(), e.getMessage().contains("does not match"));
    }
}
