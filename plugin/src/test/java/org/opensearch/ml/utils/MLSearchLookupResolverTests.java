/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.utils;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.get.GetResponse;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.index.get.GetResult;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.ConstantScoreQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.indices.TermsLookup;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

public class MLSearchLookupResolverTests extends OpenSearchTestCase {

    private Client client;
    private ThreadContext threadContext;
    private final List<GetRequest> gets = new ArrayList<>();

    @Before
    public void setup() {
        client = mock(Client.class);
        ThreadPool threadPool = mock(ThreadPool.class);
        threadContext = new ThreadContext(Settings.EMPTY);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
    }

    private void respondWith(Map<String, Object> source) {
        doAnswer(invocation -> {
            GetRequest request = invocation.getArgument(0);
            gets.add(request);
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            BytesReference bytes = BytesReference.bytes(XContentFactory.jsonBuilder().map(source));
            listener.onResponse(new GetResponse(new GetResult(request.index(), request.id(), 0, 1, 1, true, bytes, null, null)));
            return null;
        }).when(client).get(any(GetRequest.class), any());
    }

    private static QueryBuilder lookup(String id) {
        return QueryBuilders.termsLookupQuery("owner_id", new TermsLookup("user-index", id, "roles"));
    }

    public void testLookupsInQueryAndPostFilterAreReplacedWithTheFetchedTerms() {
        respondWith(Map.of("roles", List.of("a", "b")));
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.boolQuery().must(QueryBuilders.matchQuery("name", "x")).filter(lookup("1")))
            .postFilter(lookup("2"));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        verify(listener).onResponse(null);
        TermsQueryBuilder inBool = (TermsQueryBuilder) ((BoolQueryBuilder) source.query()).filter().get(0);
        assertNull(inBool.termsLookup());
        assertEquals(List.of("a", "b"), inBool.values());
        TermsQueryBuilder postFilter = (TermsQueryBuilder) source.postFilter();
        assertNull(postFilter.termsLookup());
        assertEquals(List.of("a", "b"), postFilter.values());
        assertEquals(2, gets.size());
        assertEquals("user-index", gets.get(0).index());
    }

    public void testLookupInBoolUnderConstantScoreIsResolved() {
        respondWith(Map.of("roles", List.of("a")));
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.constantScoreQuery(QueryBuilders.boolQuery().filter(lookup("1"))));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        verify(listener).onResponse(null);
        BoolQueryBuilder bool = (BoolQueryBuilder) ((ConstantScoreQueryBuilder) source.query()).innerQuery();
        assertNull(((TermsQueryBuilder) bool.filter().get(0)).termsLookup());
    }

    public void testLookupDirectlyUnderConstantScoreAndNestedIsResolved() {
        respondWith(Map.of("roles", List.of("a")));
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.constantScoreQuery(lookup("1")).boost(3f).queryName("cs"))
            .postFilter(QueryBuilders.nestedQuery("owner", lookup("2"), org.apache.lucene.search.join.ScoreMode.Max));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        verify(listener).onResponse(null);
        ConstantScoreQueryBuilder constantScore = (ConstantScoreQueryBuilder) source.query();
        assertNull(((TermsQueryBuilder) constantScore.innerQuery()).termsLookup());
        assertEquals(3f, constantScore.boost(), 0f);
        assertEquals("cs", constantScore.queryName());
        org.opensearch.index.query.NestedQueryBuilder nested = (org.opensearch.index.query.NestedQueryBuilder) source.postFilter();
        assertNull(((TermsQueryBuilder) nested.query()).termsLookup());
        assertEquals("owner", nested.path());
        assertEquals(org.apache.lucene.search.join.ScoreMode.Max, nested.scoreMode());
    }

    public void testLookupUnderBoostingIsLeftForTheValidator() {
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.boostingQuery(lookup("1"), QueryBuilders.matchAllQuery()));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        verify(listener).onResponse(null);
        verify(client, never()).get(any(GetRequest.class), any());
    }

    public void testFetchFailureIsReturnedAndTheQueryIsUnchanged() {
        OpenSearchStatusException denied = new OpenSearchStatusException("no permissions", RestStatus.FORBIDDEN);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onFailure(denied);
            return null;
        }).when(client).get(any(GetRequest.class), any());
        SearchSourceBuilder source = new SearchSourceBuilder().query(lookup("1"));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertSame(denied, captor.getValue());
        verify(listener, never()).onResponse(any());
        assertNotNull(((TermsQueryBuilder) source.query()).termsLookup());
    }

    public void testStandaloneQueryLookupIsResolved() {
        respondWith(Map.of("roles", List.of("a")));
        ActionListener<QueryBuilder> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, lookup("1"), listener);

        ArgumentCaptor<QueryBuilder> captor = ArgumentCaptor.forClass(QueryBuilder.class);
        verify(listener).onResponse(captor.capture());
        assertNull(((TermsQueryBuilder) captor.getValue()).termsLookup());
        assertEquals(List.of("a"), ((TermsQueryBuilder) captor.getValue()).values());
    }

    public void testMultiTenancyLeavesLookupsForTheValidator() {
        SearchSourceBuilder source = new SearchSourceBuilder().query(lookup("1"));
        ActionListener<Void> listener = mock(ActionListener.class);
        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, true, source, listener);
        verify(listener).onResponse(null);
        assertNotNull(((TermsQueryBuilder) source.query()).termsLookup());

        ActionListener<QueryBuilder> queryListener = mock(ActionListener.class);
        QueryBuilder query = lookup("2");
        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, true, query, queryListener);
        verify(queryListener).onResponse(query);
        verify(client, never()).get(any(GetRequest.class), any());
    }

    public void testNoLookupsAndNullInputsCompleteWithoutFetching() {
        ActionListener<Void> listener = mock(ActionListener.class);
        MLSearchLookupResolver
            .resolve(
                client,
                NamedXContentRegistry.EMPTY,
                false,
                new SearchSourceBuilder().query(QueryBuilders.termQuery("a", "b")),
                listener
            );
        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, (SearchSourceBuilder) null, listener);
        verify(listener, org.mockito.Mockito.times(2)).onResponse(null);

        ActionListener<QueryBuilder> queryListener = mock(ActionListener.class);
        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, (QueryBuilder) null, queryListener);
        verify(queryListener).onResponse(null);
        verify(client, never()).get(any(GetRequest.class), any());
    }

    public void testFetchRunsInTheCallerThreadContext() {
        threadContext.putHeader("caller", "alice");
        threadContext.putTransient("_opendistro_security_user", "alice-user");
        String[] seenHeader = new String[1];
        Object[] seenUser = new Object[1];
        doAnswer(invocation -> {
            seenHeader[0] = threadContext.getHeader("caller");
            seenUser[0] = threadContext.getTransient("_opendistro_security_user");
            GetRequest request = invocation.getArgument(0);
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            BytesReference bytes = BytesReference.bytes(XContentFactory.jsonBuilder().map(Map.of("roles", List.of("a"))));
            listener.onResponse(new GetResponse(new GetResult(request.index(), request.id(), 0, 1, 1, true, bytes, null, null)));
            return null;
        }).when(client).get(any(GetRequest.class), any());

        MLSearchLookupResolver
            .resolve(
                client,
                NamedXContentRegistry.EMPTY,
                false,
                new SearchSourceBuilder().query(lookup("1")),
                ActionListener.wrap(v -> {}, e -> fail(e.getMessage()))
            );

        assertEquals("alice", seenHeader[0]);
        assertEquals("alice-user", seenUser[0]);
    }

    public void testLookupInDisMaxIsResolved() {
        respondWith(Map.of("roles", List.of("a")));
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.disMaxQuery().add(lookup("1")).add(QueryBuilders.termQuery("x", "y")));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        verify(listener).onResponse(null);
        assertNull(
            ((TermsQueryBuilder) ((org.opensearch.index.query.DisMaxQueryBuilder) source.query()).innerQueries().get(0)).termsLookup()
        );
    }

    public void testOneFailureAmongSeveralLookupsFailsOnce() {
        OpenSearchStatusException denied = new OpenSearchStatusException("no permissions", RestStatus.FORBIDDEN);
        doAnswer(invocation -> {
            GetRequest request = invocation.getArgument(0);
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            if ("2".equals(request.id())) {
                listener.onFailure(denied);
            } else {
                BytesReference bytes = BytesReference.bytes(XContentFactory.jsonBuilder().map(Map.of("roles", List.of("a"))));
                listener.onResponse(new GetResponse(new GetResult(request.index(), request.id(), 0, 1, 1, true, bytes, null, null)));
            }
            return null;
        }).when(client).get(any(GetRequest.class), any());
        SearchSourceBuilder source = new SearchSourceBuilder()
            .query(QueryBuilders.boolQuery().filter(lookup("1")).filter(lookup("2")).filter(lookup("3")));
        ActionListener<Void> listener = mock(ActionListener.class);

        MLSearchLookupResolver.resolve(client, NamedXContentRegistry.EMPTY, false, source, listener);

        verify(listener, org.mockito.Mockito.times(1)).onFailure(denied);
        verify(listener, never()).onResponse(any());
    }

    public void testCallerThreadContextIsRestoredForTheCallback() {
        threadContext.putHeader("caller", "alice");
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            GetRequest request = invocation.getArgument(0);
            BytesReference bytes = BytesReference.bytes(XContentFactory.jsonBuilder().map(Map.of("roles", List.of("a"))));
            // Simulate the response arriving on a thread with another context.
            try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
                listener.onResponse(new GetResponse(new GetResult(request.index(), request.id(), 0, 1, 1, true, bytes, null, null)));
            }
            return null;
        }).when(client).get(any(GetRequest.class), any());
        String[] seen = new String[1];

        MLSearchLookupResolver
            .resolve(
                client,
                NamedXContentRegistry.EMPTY,
                false,
                new SearchSourceBuilder().query(lookup("1")),
                ActionListener.wrap(v -> seen[0] = threadContext.getHeader("caller"), e -> fail(e.getMessage()))
            );

        assertEquals("alice", seen[0]);
    }
}
