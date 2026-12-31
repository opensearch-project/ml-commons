/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.mcpserver;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.cluster.node.DiscoveryNodeRole.CLUSTER_MANAGER_ROLE;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.lucene.search.TotalHits;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchException;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.Version;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.bulk.BulkItemResponse;
import org.opensearch.action.bulk.BulkRequest;
import org.opensearch.action.bulk.BulkResponse;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.cluster.ClusterName;
import org.opensearch.cluster.node.DiscoveryNode;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.common.transport.TransportAddress;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.ml.cluster.DiscoveryNodeHelper;
import org.opensearch.ml.common.MLIndex;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.mcpserver.requests.register.McpToolRegisterInput;
import org.opensearch.ml.common.transport.mcpserver.requests.update.MLMcpToolsUpdateNodesRequest;
import org.opensearch.ml.common.transport.mcpserver.requests.update.McpToolUpdateInput;
import org.opensearch.ml.common.transport.mcpserver.responses.update.MLMcpToolsUpdateNodesResponse;
import org.opensearch.ml.utils.TestHelper;
import org.opensearch.search.SearchHit;
import org.opensearch.search.SearchHits;
import org.opensearch.tasks.Task;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

public class TransportMcpToolsUpdateActionTests extends OpenSearchTestCase {

    @Mock
    private TransportService transportService;
    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private ClusterService clusterService;
    @Mock
    private ThreadPool threadPool;
    @Mock
    private Client client;
    @Mock
    private NamedXContentRegistry xContentRegistry;
    @Mock
    private DiscoveryNodeHelper nodeFilter;
    @Mock
    private McpToolsHelper mcpToolsHelper;
    @Mock
    private Task task;
    @Mock
    private ActionListener<MLMcpToolsUpdateNodesResponse> listener;
    @Mock
    private MLFeatureEnabledSetting mlFeatureEnabledSetting;

    private TransportMcpToolsUpdateAction action;

    @Before
    public void setUp() throws Exception {
        super.setUp();
        MockitoAnnotations.openMocks(this);
        Settings settings = Settings.builder().put("plugins.ml_commons.mcp_server_enabled", true).build();
        when(clusterService.getSettings()).thenReturn(settings);
        when(clusterService.getClusterSettings())
            .thenReturn(new ClusterSettings(settings, Set.of(MLCommonsSettings.ML_COMMONS_MCP_SERVER_ENABLED)));
        when(clusterService.getClusterName()).thenReturn(ClusterName.DEFAULT);
        when(clusterService.localNode())
            .thenReturn(
                new DiscoveryNode(
                    "localNode",
                    new TransportAddress(InetAddress.getLoopbackAddress(), 9300),
                    Collections.emptyMap(),
                    Collections.singleton(CLUSTER_MANAGER_ROLE),
                    Version.CURRENT
                )
            );
        TestHelper.mockClientStashContext(client, settings);
        when(clusterService.state().metadata().hasIndex(MLIndex.MCP_TOOLS.getIndexName())).thenReturn(true);

        action = new TransportMcpToolsUpdateAction(
            transportService,
            mock(ActionFilters.class),
            clusterService,
            threadPool,
            client,
            xContentRegistry,
            nodeFilter,
            mcpToolsHelper,
            mlFeatureEnabledSetting
        );
        when(mlFeatureEnabledSetting.isMcpServerEnabled()).thenReturn(true);
    }

    @Test
    public void testUpdateSuccess() throws IOException {
        MLMcpToolsUpdateNodesRequest request = createTestRequest();
        mockSearchResponse(true, true);
        mockBulkResponse(false);

        action.doExecute(task, request, listener);

        ArgumentCaptor<MLMcpToolsUpdateNodesResponse> captor = ArgumentCaptor.forClass(MLMcpToolsUpdateNodesResponse.class);
        verify(listener).onResponse(captor.capture());
        MLMcpToolsUpdateNodesResponse response = captor.getValue();
        assertEquals(1, response.getNodes().size());
        assertEquals("localNode", response.getNodes().get(0).getNode().getId());
        assertTrue(response.getNodes().get(0).getUpdated());
        assertTrue(response.failures().isEmpty());
    }

    @Test
    public void testFeatureDisabled() {
        when(mlFeatureEnabledSetting.isMcpServerEnabled()).thenReturn(false);
        TransportMcpToolsUpdateAction action = new TransportMcpToolsUpdateAction(
            transportService,
            mock(ActionFilters.class),
            clusterService,
            threadPool,
            client,
            xContentRegistry,
            nodeFilter,
                mcpToolsHelper,
                mlFeatureEnabledSetting
        );
        action.doExecute(task, mock(MLMcpToolsUpdateNodesRequest.class), listener);

        ArgumentCaptor<OpenSearchException> captor = ArgumentCaptor.forClass(OpenSearchException.class);
        verify(listener).onFailure(captor.capture());
        assertEquals(
            "The MCP server is not enabled. To enable, please update the setting plugins.ml_commons.mcp_server_enabled",
            captor.getValue().getMessage()
        );
    }

    @Test
    public void test_doExecute_IndexNotExist() {
        when(clusterService.state().metadata().hasIndex(MLIndex.MCP_TOOLS.getIndexName())).thenReturn(false);

        action.doExecute(task, mock(MLMcpToolsUpdateNodesRequest.class), listener);

        ArgumentCaptor<OpenSearchException> captor = ArgumentCaptor.forClass(OpenSearchException.class);
        verify(listener).onFailure(captor.capture());
        assertTrue(captor.getValue().getMessage().contains("MCP tools index doesn't exist"));
    }

    @Test
    public void test_doExecute_IndexSearchException() throws IOException {
        MLMcpToolsUpdateNodesRequest request = createTestRequest();
        mockSearchResponse(false, false);

        action.doExecute(task, request, listener);

        ArgumentCaptor<OpenSearchException> captor = ArgumentCaptor.forClass(OpenSearchException.class);
        verify(listener).onFailure(captor.capture());
        assertEquals("Network issue", captor.getValue().getMessage());
    }

    @Test
    public void test_doExecute_allToolsNotExist() throws IOException {
        MLMcpToolsUpdateNodesRequest request = createTestRequest();
        mockSearchResponse(true, false);

        action.doExecute(task, request, listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        Exception exception = captor.getValue();
        assertEquals("Failed to update tools as none of them is found in index", exception.getMessage());
        assertTrue(exception instanceof OpenSearchStatusException);
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) exception).status());
    }

    @Test
    public void test_doExecute_partialToolsNotExist() throws IOException {
        McpToolUpdateInput tool1 = new McpToolUpdateInput(
            "ListIndexTool",
            "Updated tool",
            Map.of("threshold", "80%"),
            Map.of("type", "object"),
            null,
            null
        );
        McpToolUpdateInput tool2 = new McpToolUpdateInput(
            "SearchIndexTool",
            "Updated tool",
            Map.of("threshold", "80%"),
            Map.of("type", "object"),
            null,
            null
        );
        MLMcpToolsUpdateNodesRequest request = new MLMcpToolsUpdateNodesRequest(new String[] { "mockNodeId" }, List.of(tool1, tool2));
        mockSearchResponse(true, true);

        action.doExecute(task, request, listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        Exception exception = captor.getValue();
        assertEquals("Failed to find one or more requested tools in system index", exception.getMessage());
        assertTrue(exception instanceof OpenSearchStatusException);
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) exception).status());
    }

    @Test
    public void test_doExecute_bulkUpdateFailure() throws IOException {
        MLMcpToolsUpdateNodesRequest request = createTestRequest();
        mockSearchResponse(true, true);
        mockBulkResponse(true);

        action.doExecute(task, request, listener);

        ArgumentCaptor<OpenSearchException> captor = ArgumentCaptor.forClass(OpenSearchException.class);
        verify(listener).onFailure(captor.capture());
        assertEquals("Failed to update 1 tool(s) in system index", captor.getValue().getMessage());
    }

    @Test
    public void test_doExecute_bulkUpdatePartialFailure() throws IOException {
        MLMcpToolsUpdateNodesRequest request = createTestRequest();
        mockSearchResponse(true, true);
        mockPartialBulkResponse();

        action.doExecute(task, request, listener);

        ArgumentCaptor<OpenSearchException> captor = ArgumentCaptor.forClass(OpenSearchException.class);
        verify(listener).onFailure(captor.capture());
        assertEquals("Failed to update 1 tool(s) in system index", captor.getValue().getMessage());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUpdate_WritesWholeToolWithRequestFieldsReplaced() throws IOException {
        Map<String, Object> storedSource = Map
            .of(
                "name",
                "ListIndexTool",
                "type",
                "ListIndexTool",
                "description",
                "stored description",
                "parameters",
                Map.of("kept", "v1", "removed", "v2"),
                "attributes",
                Map.of("input_schema", Map.of("properties", Map.of("indices", Map.of(), "removed_arg", Map.of()))),
                "create_time",
                1L
            );
        SearchHit hit = new SearchHit(0, "ListIndexTool", null, null);
        hit.sourceRef(BytesReference.bytes(XContentFactory.jsonBuilder().map(storedSource)));
        hit.setSeqNo(7L);
        hit.setPrimaryTerm(3L);
        SearchResponse searchResponse = mock(SearchResponse.class);
        when(searchResponse.getHits())
            .thenReturn(new SearchHits(new SearchHit[] { hit }, new TotalHits(1, TotalHits.Relation.EQUAL_TO), 1.0f));
        doAnswer(inv -> {
            ActionListener<SearchResponse> searchListener = inv.getArgument(1);
            searchListener.onResponse(searchResponse);
            return null;
        }).when(mcpToolsHelper).searchToolsWithPrimaryTermAndSeqNo(any(), any());
        mockBulkResponse(false);

        Map<String, Object> newAttributes = Map.of("input_schema", Map.of("properties", Map.of("indices", Map.of())));
        McpToolUpdateInput tool = new McpToolUpdateInput("ListIndexTool", null, Map.of("kept", "v1"), newAttributes, null, null);
        List<McpToolUpdateInput> tools = new ArrayList<>();
        tools.add(tool);
        action.doExecute(task, new MLMcpToolsUpdateNodesRequest(new String[] { "mockNodeId" }, tools), listener);

        ArgumentCaptor<BulkRequest> bulkCaptor = ArgumentCaptor.forClass(BulkRequest.class);
        verify(client).bulk(bulkCaptor.capture(), any());
        assertEquals(1, bulkCaptor.getValue().requests().size());
        IndexRequest indexRequest = (IndexRequest) bulkCaptor.getValue().requests().get(0);
        assertEquals(MLIndex.MCP_TOOLS.getIndexName(), indexRequest.index());
        assertEquals("ListIndexTool", indexRequest.id());
        assertEquals(7L, indexRequest.ifSeqNo());
        assertEquals(3L, indexRequest.ifPrimaryTerm());
        Map<String, Object> written = indexRequest.sourceAsMap();
        assertEquals(Map.of("kept", "v1"), written.get("parameters"));
        assertEquals(newAttributes, written.get("attributes"));
        assertEquals("ListIndexTool", written.get("type"));
        assertEquals("stored description", written.get("description"));
        assertEquals(1, ((Number) written.get("create_time")).intValue());
        assertNotNull(written.get("last_update_time"));
        verify(listener).onResponse(any(MLMcpToolsUpdateNodesResponse.class));
    }

    private MLMcpToolsUpdateNodesRequest createTestRequest() {
        McpToolUpdateInput tool = new McpToolUpdateInput("ListIndexTool", null, null, null, null, null);
        List<McpToolUpdateInput> tools = new ArrayList<>();
        tools.add(tool);
        return new MLMcpToolsUpdateNodesRequest(new String[] { "mockNodeId" }, tools);
    }

    private void mockSearchResponse(boolean success, boolean hasResult) throws IOException {
        SearchResponse searchResponse = TestHelper.createSearchResponse(getRegisterMcpTool(), 1);
        doAnswer(inv -> {
            ActionListener<SearchResponse> listener = inv.getArgument(1);
            if (success) {
                if (hasResult) {
                    listener.onResponse(searchResponse);
                } else {
                    listener.onResponse(TestHelper.createSearchResponse(null, 0));
                }
            } else {
                listener.onFailure(new OpenSearchException("Network issue"));
            }
            return null;
        }).when(mcpToolsHelper).searchToolsWithPrimaryTermAndSeqNo(any(), any());
    }

    private McpToolRegisterInput getRegisterMcpTool() {
        McpToolRegisterInput registerMcpTool = new McpToolRegisterInput(
            "ListIndexTool",
            "ListIndexTool",
            "OpenSearch index name list, separated by comma. for example: [\\\"index1\\\", \\\"index2\\\"], use empty array [] to list all indices in the cluster",
            Map.of(),
            Map
                .of(
                    "type",
                    "object",
                    "properties",
                    Map.of("indices", Map.of("type", "array", "items", Map.of("type", "string"))),
                    "additionalProperties",
                    false
                ),
            null,
            null
        );
        registerMcpTool.setVersion(1L);
        return registerMcpTool;
    }

    private void mockPartialBulkResponse() {
        doAnswer(inv -> {
            ActionListener<BulkResponse> listener = inv.getArgument(1);
            BulkResponse bulkResponse = mock(BulkResponse.class);
            when(bulkResponse.hasFailures()).thenReturn(true);
            BulkItemResponse[] responses = new BulkItemResponse[2];
            BulkItemResponse succeedBulkItemResponse = createSucceedBulkItemResponse();
            BulkItemResponse failedBulkItemResponse = createFailedBulkItemResponse();
            responses[0] = succeedBulkItemResponse;
            responses[1] = failedBulkItemResponse;
            when(bulkResponse.getItems()).thenReturn(responses);
            listener.onResponse(bulkResponse);
            return null;
        }).when(client).bulk(any(), any());
    }

    private void mockBulkResponse(boolean hasFailures) {
        doAnswer(inv -> {
            ActionListener<BulkResponse> listener = inv.getArgument(1);
            BulkResponse bulkResponse = mock(BulkResponse.class);
            when(bulkResponse.hasFailures()).thenReturn(hasFailures);
            BulkItemResponse[] responses = new BulkItemResponse[1];
            BulkItemResponse bulkItemResponse = createFailedBulkItemResponse();
            responses[0] = bulkItemResponse;
            when(bulkResponse.getItems()).thenReturn(responses);
            listener.onResponse(bulkResponse);
            return null;
        }).when(client).bulk(any(), any());
    }

    private BulkItemResponse createSucceedBulkItemResponse() {
        BulkItemResponse bulkItemResponse = mock(BulkItemResponse.class);
        when(bulkItemResponse.getId()).thenReturn("ListIndexTool");
        when(bulkItemResponse.isFailed()).thenReturn(false);
        DocWriteResponse docWriteResponse = mock(DocWriteResponse.class);
        when(docWriteResponse.getVersion()).thenReturn(2L);
        when(bulkItemResponse.getResponse()).thenReturn(docWriteResponse);
        return bulkItemResponse;
    }

    private BulkItemResponse createFailedBulkItemResponse() {
        BulkItemResponse bulkItemResponse = mock(BulkItemResponse.class);
        when(bulkItemResponse.getId()).thenReturn("ListIndexTool");
        when(bulkItemResponse.isFailed()).thenReturn(true);
        BulkItemResponse.Failure failure = new BulkItemResponse.Failure(
            "mock_index",
            "ListIndexTool",
            new RuntimeException("Network issue")
        );
        when(bulkItemResponse.getFailure()).thenReturn(failure);
        return bulkItemResponse;
    }
}
