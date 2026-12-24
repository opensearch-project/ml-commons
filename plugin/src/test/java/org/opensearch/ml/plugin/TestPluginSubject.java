/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.plugin;

import java.security.Principal;
import java.util.Map;

import org.opensearch.common.CheckedRunnable;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.identity.PluginSubject;
import org.opensearch.ml.common.PluginSdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.transport.client.Client;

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
        return new PluginSdkClient(SdkClientFactory.createSdkClient(pluginClient(delegate), NamedXContentRegistry.EMPTY, Map.of()));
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
