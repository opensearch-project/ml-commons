/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.tasks;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.apache.lucene.search.TotalHits;
import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.search.ShardSearchFailure;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.indices.TermsLookup;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.search.MLSearchActionRequest;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.SearchDataObjectRequest;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.search.SearchHit;
import org.opensearch.search.SearchHits;
import org.opensearch.search.aggregations.AggregationBuilders;
import org.opensearch.search.aggregations.InternalAggregations;
import org.opensearch.search.builder.PointInTimeBuilder;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.internal.InternalSearchResponse;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

public class SearchTaskTransportActionTests extends OpenSearchTestCase {
    @Mock
    Client client;
    SdkClient sdkClient;

    SearchResponse searchResponse;
    @Mock
    NamedXContentRegistry namedXContentRegistry;

    @Mock
    TransportService transportService;

    @Mock
    ActionFilters actionFilters;

    @Mock
    private MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Mock
    SearchRequest searchRequest;

    @Mock
    ActionListener<SearchResponse> actionListener;

    SearchTaskTransportAction searchTaskTransportAction;

    @Mock
    private ModelAccessControlHelper modelAccessControlHelper;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        sdkClient = spy(SdkClientFactory.createSdkClient(client, NamedXContentRegistry.EMPTY, Collections.emptyMap()));
        when(mlFeatureEnabledSetting.isMultiTenancyEnabled()).thenReturn(false);
        searchTaskTransportAction = new SearchTaskTransportAction(
            transportService,
            actionFilters,
            client,
            sdkClient,
            mlFeatureEnabledSetting
        );
        ThreadPool threadPool = mock(ThreadPool.class);
        when(client.threadPool()).thenReturn(threadPool);
        ThreadContext threadContext = new ThreadContext(Settings.EMPTY);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        SearchHits searchHits = new SearchHits(new SearchHit[0], new TotalHits(0L, TotalHits.Relation.EQUAL_TO), Float.NaN);
        InternalSearchResponse internalSearchResponse = new InternalSearchResponse(
            searchHits,
            InternalAggregations.EMPTY,
            null,
            null,
            false,
            null,
            0
        );
        searchResponse = new SearchResponse(
            internalSearchResponse,
            null,
            0,
            0,
            0,
            1,
            ShardSearchFailure.EMPTY_ARRAY,
            mock(SearchResponse.Clusters.class),
            null
        );

    }

    public void test_DoExecute() {
        SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
        SearchRequest request = new SearchRequest("my_index").source(sourceBuilder);
        MLSearchActionRequest mlSearchActionRequest = new MLSearchActionRequest(request, null);

        // Mock the response
        doAnswer(invocation -> {
            ActionListener<SearchResponse> listener = invocation.getArgument(1);
            listener.onResponse(searchResponse);
            return null;
        }).when(client).search(any(SearchRequest.class), any(ActionListener.class));

        // Execute the action
        searchTaskTransportAction.doExecute(null, mlSearchActionRequest, actionListener);

        // Verify the response
        ArgumentCaptor<SearchResponse> responseCaptor = ArgumentCaptor.forClass(SearchResponse.class);
        verify(actionListener).onResponse(responseCaptor.capture());

        SearchResponse capturedResponse = responseCaptor.getValue();
        assertEquals(searchResponse.getHits().getTotalHits(), capturedResponse.getHits().getTotalHits());
        assertEquals(searchResponse.getHits().getHits().length, capturedResponse.getHits().getHits().length);
        assertEquals(searchResponse.status(), capturedResponse.status());
    }

    public void test_DoExecute_RejectsInlineSearchPipeline() {
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.matchAllQuery())
            .searchPipelineSource(Map.of("response_processors", List.of()));
        assertRejected(new SearchRequest().source(source), "[search_pipeline]");
    }

    public void test_DoExecute_RejectsTermsLookup() {
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.termsLookupQuery("name", new TermsLookup(".plugins-ml-config", "master_key", "master_key")));
        assertRejected(new SearchRequest().source(source), "[terms lookup]");
    }

    public void test_DoExecute_RejectsPointInTime() {
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.matchAllQuery())
            .pointInTimeBuilder(new PointInTimeBuilder("pit-on-another-index"));
        assertRejected(new SearchRequest().source(source), "[pit]");
    }

    public void test_DoExecute_AcceptsAggregationsAndProfileWithoutMultiTenancy() {
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.termQuery("state", "FAILED"))
            .profile(true)
            .aggregation(AggregationBuilders.global("all").subAggregation(AggregationBuilders.topHits("latest").size(1)));
        sdkClient = mock(SdkClient.class);
        when(sdkClient.searchDataObjectAsync(any())).thenReturn(new CompletableFuture<>());
        searchTaskTransportAction = new SearchTaskTransportAction(
            transportService,
            actionFilters,
            client,
            sdkClient,
            mlFeatureEnabledSetting
        );

        searchTaskTransportAction.doExecute(null, new MLSearchActionRequest(new SearchRequest().source(source), null), actionListener);

        verify(sdkClient).searchDataObjectAsync(any());
        verify(actionListener, never()).onFailure(any());
    }

    public void test_DoExecute_AlwaysSearchesTheTaskIndex() {
        sdkClient = mock(SdkClient.class);
        when(sdkClient.searchDataObjectAsync(any())).thenReturn(new CompletableFuture<>());
        searchTaskTransportAction = new SearchTaskTransportAction(
            transportService,
            actionFilters,
            client,
            sdkClient,
            mlFeatureEnabledSetting
        );
        SearchRequest request = new SearchRequest(".plugins-ml-config")
            .source(new SearchSourceBuilder().query(QueryBuilders.matchAllQuery()));

        searchTaskTransportAction.doExecute(null, new MLSearchActionRequest(request, null), actionListener);

        ArgumentCaptor<SearchDataObjectRequest> captor = ArgumentCaptor.forClass(SearchDataObjectRequest.class);
        verify(sdkClient).searchDataObjectAsync(captor.capture());
        assertArrayEquals(new String[] { ".plugins-ml-task" }, captor.getValue().indices());
    }

    public void test_DoExecute_RejectsGlobalAggregationWithMultiTenancy() {
        when(mlFeatureEnabledSetting.isMultiTenancyEnabled()).thenReturn(true);
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.matchAllQuery())
            .aggregation(AggregationBuilders.global("all").subAggregation(AggregationBuilders.topHits("latest").size(1)));
        searchTaskTransportAction.doExecute(null, new MLSearchActionRequest(new SearchRequest().source(source), "tenant-1"), actionListener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertTrue(captor.getValue().getMessage(), captor.getValue().getMessage().contains("[global]"));
    }

    private void assertRejected(SearchRequest request, String expected) {
        searchTaskTransportAction.doExecute(null, new MLSearchActionRequest(request, null), actionListener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof OpenSearchStatusException);
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) captor.getValue()).status());
        assertTrue(captor.getValue().getMessage(), captor.getValue().getMessage().contains(expected));
        verify(client, never()).search(any(SearchRequest.class), any(ActionListener.class));
        verify(sdkClient, never()).searchDataObjectAsync(any());
    }
}
