/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.plugin;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;

import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionType;
import org.opensearch.action.bulk.BulkAction;
import org.opensearch.action.bulk.BulkRequest;
import org.opensearch.action.bulk.BulkResponse;
import org.opensearch.action.get.GetAction;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexAction;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.search.SearchAction;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.update.UpdateAction;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.common.CheckedRunnable;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.action.ActionResponse;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.identity.PluginSubject;
import org.opensearch.ml.common.PluginSdkClient;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.FilterClient;

/** Runs its body in a stashed context that carries a marker, as a real plugin subject runs it as the plugin. */
public final class TestPluginSubject implements PluginSubject {

    /** The transient header that marks a request sent as the plugin subject. */
    public static final String MARKER = "ml-test-subject-marker";

    /** The value of {@link #MARKER} while the body runs. */
    public static final String VALUE = "ml-test-subject";

    /** A header that tests put on the caller's context, which the subject's stashed context does not carry. */
    public static final String CALLER_HEADER = "caller-header";

    private final ThreadContext threadContext;

    /**
     * Creates a subject that stashes the given context.
     *
     * @param threadContext the context of the client the subject runs with
     */
    public TestPluginSubject(ThreadContext threadContext) {
        this.threadContext = threadContext;
    }

    /**
     * Builds a plugin client over the given client, with a test subject on the client's thread context.
     *
     * @param delegate the client whose actions the plugin client runs
     * @return the plugin client
     */
    public static PluginClient pluginClient(Client delegate) {
        PluginClient pluginClient = new PluginClient(delegate);
        pluginClient.setSubject(new TestPluginSubject(delegate.threadPool().getThreadContext()));
        return pluginClient;
    }

    /**
     * Builds a plugin SdkClient on the local cluster over {@link #pluginClient(Client)}.
     *
     * @param delegate the client whose actions the plugin client runs
     * @return the plugin SdkClient
     */
    public static PluginSdkClient pluginSdkClient(Client delegate) {
        return pluginSdkClient(pluginClient(delegate));
    }

    /**
     * Builds a plugin SdkClient on the local cluster over the given plugin client.
     *
     * @param pluginClient the plugin client that the SdkClient's calls reach
     * @return the plugin SdkClient
     */
    public static PluginSdkClient pluginSdkClient(PluginClient pluginClient) {
        // create() reads only the type of the node's SdkClient, so a local one over the plugin client selects the local cluster.
        SdkClient localSdkClient = SdkClientFactory.createSdkClient(pluginClient, NamedXContentRegistry.EMPTY, Map.of());
        return PluginSdkClient.create(localSdkClient, pluginClient, NamedXContentRegistry.EMPTY, Map.of(), ForkJoinPool.commonPool());
    }

    /**
     * Builds the plugin SdkClient holder that {@link PluginSdkClient#create} gives for an SdkClient. For a mock SdkClient,
     * which is not on the local cluster, the holder returns that mock.
     *
     * @param sdkClient the node SdkClient
     * @param pluginClient the plugin client for a local SdkClient
     * @return the holder
     */
    public static PluginSdkClient pluginSdkClient(SdkClient sdkClient, Client pluginClient) {
        return PluginSdkClient.create(sdkClient, pluginClient, NamedXContentRegistry.EMPTY, Map.of(), Runnable::run);
    }

    /**
     * Builds a plugin client over a mock client whose typed get, index, update, search and bulk methods a test stubs. The
     * plugin client sends those actions to the typed methods, so the stubs and verifications on the mock still apply.
     *
     * @param mock the mock client, whose thread pool must already be stubbed
     * @return the plugin client
     */
    public static PluginClient pluginClientOverTypedMethods(Client mock) {
        PluginClient pluginClient = new PluginClient(new FilterClient(mock) {
            @Override
            @SuppressWarnings("unchecked")
            protected <Request extends ActionRequest, Response extends ActionResponse> void doExecute(
                ActionType<Response> action,
                Request request,
                ActionListener<Response> listener
            ) {
                if (action == GetAction.INSTANCE) {
                    mock.get((GetRequest) request, (ActionListener<GetResponse>) listener);
                } else if (action == IndexAction.INSTANCE) {
                    mock.index((IndexRequest) request, (ActionListener<IndexResponse>) listener);
                } else if (action == UpdateAction.INSTANCE) {
                    mock.update((UpdateRequest) request, (ActionListener<UpdateResponse>) listener);
                } else if (action == SearchAction.INSTANCE) {
                    mock.search((SearchRequest) request, (ActionListener<SearchResponse>) listener);
                } else if (action == BulkAction.INSTANCE) {
                    mock.bulk((BulkRequest) request, (ActionListener<BulkResponse>) listener);
                } else {
                    super.doExecute(action, request, listener);
                }
            }
        });
        pluginClient.setSubject(new TestPluginSubject(mock.threadPool().getThreadContext()));
        return pluginClient;
    }

    /**
     * Stubs an action on a mock client to answer with a response. Each call that runs as the subject, without the caller's
     * header, adds a name to a list.
     *
     * @param client the mock client under the plugin client
     * @param action the action to stub
     * @param response the response to answer with
     * @param name the name to record for a call that runs as the subject
     * @param callsAsSubject the list that collects the names
     * @param <R> the response type
     */
    public static <R extends ActionResponse> void answer(
        Client client,
        ActionType<R> action,
        R response,
        String name,
        List<String> callsAsSubject
    ) {
        doAnswer(invocation -> {
            ThreadContext threadContext = client.threadPool().getThreadContext();
            if (runsAsSubject(threadContext) && threadContext.getHeader(CALLER_HEADER) == null) {
                callsAsSubject.add(name);
            }
            ActionListener<R> listener = invocation.getArgument(2);
            listener.onResponse(response);
            return null;
        }).when(client).execute(eq(action), any(), any());
    }

    /**
     * Tells if the current thread runs as the plugin subject.
     *
     * @param threadContext the context to check
     * @return true while the subject's body runs
     */
    public static boolean runsAsSubject(ThreadContext threadContext) {
        return VALUE.equals(threadContext.getTransient(MARKER));
    }

    @Override
    public Principal getPrincipal() {
        return () -> "plugin:ml-test";
    }

    @Override
    public <E extends Exception> void runAs(CheckedRunnable<E> runnable) throws E {
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(MARKER, VALUE);
            runnable.run();
        }
    }
}
