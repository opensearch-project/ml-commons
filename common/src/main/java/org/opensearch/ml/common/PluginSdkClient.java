/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;

import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.LocalClusterIndicesClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.transport.client.Client;

/**
 * Holds the {@link SdkClient} that reads and writes ML Commons system indices as the plugin subject.
 * <p>
 * A separate holder type keeps a single {@link SdkClient} binding in the injector, which stays the client that runs as the
 * caller.
 */
public final class PluginSdkClient {

    private final SdkClient sdkClient;

    /**
     * Wraps an SdkClient that already runs as the plugin subject.
     *
     * @param sdkClient the client for ML Commons system indices
     */
    public PluginSdkClient(SdkClient sdkClient) {
        this.sdkClient = Objects.requireNonNull(sdkClient, "sdkClient");
    }

    /**
     * Builds the holder for a node. On the local cluster it builds a second SdkClient over the plugin client. With a remote
     * metadata store it reuses the existing client, because the node's thread context does not reach that store.
     *
     * @param nodeSdkClient the SdkClient that runs as the caller
     * @param pluginClient the client that runs transport actions as the plugin subject
     * @param xContentRegistry the registry that parses responses
     * @param metadataSettings the settings that {@code nodeSdkClient} was built with
     * @param executor the default executor of the new client
     * @return the holder
     */
    public static PluginSdkClient create(
        SdkClient nodeSdkClient,
        Client pluginClient,
        NamedXContentRegistry xContentRegistry,
        Map<String, String> metadataSettings,
        Executor executor
    ) {
        if (nodeSdkClient.getDelegate() instanceof LocalClusterIndicesClient) {
            return new PluginSdkClient(SdkClientFactory.createSdkClient(pluginClient, xContentRegistry, metadataSettings, executor));
        }
        return new PluginSdkClient(nodeSdkClient);
    }

    /**
     * Returns the SdkClient for ML Commons system indices.
     *
     * @return the client that runs as the plugin subject on the local cluster
     */
    public SdkClient get() {
        return sdkClient;
    }
}
