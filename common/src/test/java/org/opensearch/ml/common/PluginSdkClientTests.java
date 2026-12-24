/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;

import org.junit.Test;
import org.opensearch.action.get.GetRequest;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.SdkClientDelegate;
import org.opensearch.remote.metadata.client.impl.LocalClusterIndicesClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.transport.client.Client;

public class PluginSdkClientTests {

    @Test
    public void testCreate_LocalClusterBuildsAClientOverThePluginClient() {
        Client nodeClient = mock(Client.class);
        Client pluginClient = mock(Client.class);
        SdkClient nodeSdkClient = SdkClientFactory.createSdkClient(nodeClient, NamedXContentRegistry.EMPTY, Map.of());

        PluginSdkClient holder = PluginSdkClient.create(nodeSdkClient, pluginClient, NamedXContentRegistry.EMPTY, Map.of(), Runnable::run);
        holder.get().getDataObjectAsync(GetDataObjectRequest.builder().index(CommonValue.ML_TASK_INDEX).id("task-id").build());

        assertNotSame(nodeSdkClient, holder.get());
        assertTrue(holder.get().getDelegate() instanceof LocalClusterIndicesClient);
        verify(pluginClient).get(any(GetRequest.class), any());
        verifyNoInteractions(nodeClient);
    }

    @Test
    public void testCreate_RemoteMetadataStoreReusesTheNodeClient() {
        SdkClient remoteSdkClient = new SdkClient(mock(SdkClientDelegate.class), true, null);
        Client pluginClient = mock(Client.class);

        PluginSdkClient holder = PluginSdkClient
            .create(remoteSdkClient, pluginClient, NamedXContentRegistry.EMPTY, Map.of(), Runnable::run);

        assertSame(remoteSdkClient, holder.get());
        verifyNoInteractions(pluginClient);
    }

    @Test
    public void testConstructor_RejectsNull() {
        assertThrows(NullPointerException.class, () -> new PluginSdkClient(null));
    }
}
