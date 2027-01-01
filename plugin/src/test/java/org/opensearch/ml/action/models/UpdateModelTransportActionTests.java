/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.models;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.cluster.node.DiscoveryNodeRole.CLUSTER_MANAGER_ROLE;
import static org.opensearch.index.seqno.SequenceNumbers.UNASSIGNED_PRIMARY_TERM;
import static org.opensearch.index.seqno.SequenceNumbers.UNASSIGNED_SEQ_NO;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MCP_CONNECTOR_DISABLED_MESSAGE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_VERTEXAI_CONNECTOR_DISABLED_MESSAGE;
import static org.opensearch.ml.utils.TestHelper.clusterSetting;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.Version;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.FailedNodeException;
import org.opensearch.action.LatchedActionListener;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.node.DiscoveryNode;
import org.opensearch.cluster.node.DiscoveryNodes;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.common.transport.TransportAddress;
import org.opensearch.core.index.Index;
import org.opensearch.core.index.shard.ShardId;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.engine.VersionConflictEngineException;
import org.opensearch.index.get.GetResult;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.MLModelGroup;
import org.opensearch.ml.common.connector.AbstractConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.connector.McpConnector;
import org.opensearch.ml.common.connector.McpStreamableHttpConnector;
import org.opensearch.ml.common.controller.MLRateLimiter;
import org.opensearch.ml.common.exception.MLResourceNotFoundException;
import org.opensearch.ml.common.model.BatchInferenceConfig;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;
import org.opensearch.ml.common.transport.model.MLUpdateModelInput;
import org.opensearch.ml.common.transport.model.MLUpdateModelRequest;
import org.opensearch.ml.common.transport.update_cache.MLUpdateModelCacheAction;
import org.opensearch.ml.common.transport.update_cache.MLUpdateModelCacheNodesResponse;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.ml.model.MLModelGroupManager;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.tasks.Task;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableList;

public class UpdateModelTransportActionTests extends OpenSearchTestCase {

    @Mock
    ThreadPool threadPool;

    @Mock
    Client client;
    private SdkClient sdkClient;

    @Mock
    Task task;

    @Mock
    TransportService transportService;

    @Mock
    ActionFilters actionFilters;

    @Mock
    ActionListener<UpdateResponse> actionListener;

    @Mock
    MLUpdateModelInput mockUpdateModelInput;

    @Mock
    MLUpdateModelRequest mockUpdateModelRequest;

    @Mock
    MLModel mockModel;

    @Mock
    MLModelManager mlModelManager;

    @Mock
    MLModelGroupManager mlModelGroupManager;

    @Mock
    private MLFeatureEnabledSetting mlFeatureEnabledSetting;

    private ModelAccessControlHelper modelAccessControlHelper;

    @Mock
    private ConnectorAccessControlHelper connectorAccessControlHelper;

    @Mock
    MLUpdateModelCacheNodesResponse updateModelCacheNodesResponse;

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    private ShardId shardId;

    private Settings settings;

    Connector testConnector;

    UpdateResponse updateResponse;

    UpdateModelTransportAction transportUpdateModelAction;

    MLUpdateModelRequest updateLocalModelRequest;

    MLUpdateModelInput updateLocalModelInput;

    MLModel mlModelWithNullFunctionName;

    MLModel localModel;

    ThreadContext threadContext;

    @Mock
    ClusterState clusterState;

    @Mock
    ClusterService clusterService;

    @Mock
    MLEngine mlEngine;

    @Mock
    MLIndicesHandler mlIndicesHandler;

    @Mock
    NamedXContentRegistry xContentRegistry;

    private static final List<String> TRUSTED_CONNECTOR_ENDPOINTS_REGEXES = ImmutableList.of("^https://api\\.test\\.com/.*$");

    @Before
    public void setup() throws IOException {
        MockitoAnnotations.openMocks(this);
        doAnswer(invocation -> {
            ActionListener<List<String>> listener = invocation.getArgument(2);
            listener.onResponse(List.of("mock"));
            return null;
        }).when(mlEngine).encrypt(any(), any(), any());
        settings = Settings
            .builder()
            .putList(ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.getKey(), TRUSTED_CONNECTOR_ENDPOINTS_REGEXES)
            .put(ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED.getKey(), true)
            .build();
        sdkClient = SdkClientFactory.createSdkClient(client, NamedXContentRegistry.EMPTY, Collections.emptyMap());
        updateLocalModelInput = MLUpdateModelInput
            .builder()
            .modelId("test_model_id")
            .name("updated_test_name")
            .description("updated_test_description")
            .modelGroupId("updated_test_model_group_id")
            .build();
        updateLocalModelRequest = MLUpdateModelRequest.builder().updateModelInput(updateLocalModelInput).build();

        mlModelWithNullFunctionName = MLModel
            .builder()
            .modelId("test_model_id")
            .name("test_name")
            .modelGroupId("test_model_group_id")
            .description("test_description")
            .modelState(MLModelState.REGISTERED)
            .build();

        ClusterSettings clusterSettings = clusterSetting(
            settings,
            ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX,
            ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED
        );

        InetAddress inetAddress1 = InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, (byte) 0, (byte) 1 });
        InetAddress inetAddress2 = InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, (byte) 0, (byte) 2 });

        DiscoveryNode node1 = new DiscoveryNode(
            "foo1",
            "foo1",
            new TransportAddress(inetAddress1, 9300),
            Collections.emptyMap(),
            Collections.singleton(CLUSTER_MANAGER_ROLE),
            Version.CURRENT
        );

        DiscoveryNode node2 = new DiscoveryNode(
            "foo2",
            "foo2",
            new TransportAddress(inetAddress2, 9300),
            Collections.emptyMap(),
            Collections.singleton(CLUSTER_MANAGER_ROLE),
            Version.CURRENT
        );

        DiscoveryNodes nodes = DiscoveryNodes.builder().add(node1).add(node2).build();
        String[] targetNodeIds = new String[] { node1.getId(), node2.getId() };

        localModel = prepareMLModel("TEXT_EMBEDDING");
        threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(clusterService.state()).thenReturn(clusterState);
        when(clusterService.getSettings()).thenReturn(settings);
        when(clusterService.getClusterSettings()).thenReturn(clusterSettings);
        when(clusterState.nodes()).thenReturn(nodes);
        when(mlModelManager.getWorkerNodes("test_model_id", FunctionName.REMOTE)).thenReturn(targetNodeIds);

        shardId = new ShardId(new Index("indexName", "uuid"), 1);
        updateResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.UPDATED);

        modelAccessControlHelper = spy(new ModelAccessControlHelper(clusterService, settings));

        transportUpdateModelAction = spy(
            new UpdateModelTransportAction(
                transportService,
                actionFilters,
                client,
                sdkClient,
                connectorAccessControlHelper,
                modelAccessControlHelper,
                mlModelManager,
                mlModelGroupManager,
                settings,
                clusterService,
                mlEngine,
                mlFeatureEnabledSetting,
                mlIndicesHandler
            )
        );
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initModelIndexIfAbsent(isA(ActionListener.class));

        testConnector = HttpConnector
            .builder()
            .name("test")
            .protocol("http")
            .version("1")
            .credential(Map.of("api_key", "credential_value"))
            .parameters(Map.of("param1", "value1"))
            .actions(
                Arrays
                    .asList(
                        ConnectorAction
                            .builder()
                            .actionType(ConnectorAction.ActionType.PREDICT)
                            .method("POST")
                            .url("https://api.test.com/v1/test")
                            .headers(Map.of("Authorization", "Bearer ${credential.api_key}"))
                            .requestBody("{ \"model\": \"${parameters.model}\", \"messages\": ${parameters.messages} }")
                            .build()
                    )
            )
            .build();

        // A connector_id swap now loads the incoming connector to check it can back a model. Default to a
        // usable one; tests that care about the rejection re-stub this with an MCP connector.
        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(2);
            listener.onResponse(testConnector);
            return null;
        }).when(mlModelManager).getConnector(any(), any(), isA(ActionListener.class));

        // TODO eventually remove if migrated to sdkClient
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(4);
            listener.onResponse(true);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(any(), eq("test_model_group_id"), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(7);
            listener.onResponse(true);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(
                any(),
                any(),
                any(),
                eq("test_model_group_id"),
                any(),
                any(),
                any(SdkClient.class),
                isA(ActionListener.class)
            );

        // TODO eventually remove if migrated to sdkClient
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(4);
            listener.onResponse(true);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(any(), eq("updated_test_model_group_id"), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(7);
            listener.onResponse(true);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(
                any(),
                any(),
                any(),
                eq("updated_test_model_group_id"),
                any(),
                any(),
                any(SdkClient.class),
                isA(ActionListener.class)
            );

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(5);
            listener.onResponse(true);
            return null;
        }).when(connectorAccessControlHelper).validateConnectorAccess(any(), any(), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(updateResponse);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        PlainActionFuture<UpdateResponse> future = PlainActionFuture.newFuture();
        future.onResponse(updateResponse);
        when(client.update(any(UpdateRequest.class))).thenReturn(future);

        // TODO eventually remove if migrated to sdkClient
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(3);
            listener.onResponse(localModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(localModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        MLModelGroup modelGroup = MLModelGroup
            .builder()
            .modelGroupId("updated_test_model_group_id")
            .name("test")
            .description("this is test group")
            .latestVersion(1)
            .backendRoles(Arrays.asList("role1", "role2"))
            .owner(new User())
            .access(AccessMode.PUBLIC.name())
            .build();

        GetResponse getResponse = prepareGetResponse(modelGroup);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(2);
            listener.onResponse(getResponse);
            return null;
        }).when(mlModelGroupManager).getModelGroupResponse(eq(sdkClient), eq("updated_test_model_group_id"), isA(ActionListener.class));
    }

    @Test
    public void testUpdateLocalModelSuccess() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelWithoutRegisterToNewModelGroupSuccess() throws InterruptedException {
        updateLocalModelRequest.getUpdateModelInput().setModelGroupId(null);
        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelWithRegisterToSameModelGroupSuccess() throws InterruptedException {
        updateLocalModelRequest.getUpdateModelInput().setModelGroupId("test_model_group_id");
        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateRemoteModelWithLocalInformationSuccess() throws InterruptedException {
        MLModel remoteModel = prepareMLModel("REMOTE_EXTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateExternalRemoteModelWithExternalRemoteInformationSuccess() throws InterruptedException {
        MLModel remoteModel = prepareMLModel("REMOTE_EXTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    /**
     * The stored model is parsed without decrypting or stripping its credential, so connector.credential holds
     * ciphertext. An update that edits anything other than the credential must not hand that ciphertext back to
     * encrypt() - doing so stores ciphertext-of-ciphertext and destroys the credential.
     */
    @Test
    public void testUpdateInternalRemoteModel_omittedCredentialIsNotReEncrypted() throws InterruptedException {
        MLModel remoteModel = prepareMLModel("REMOTE_INTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        // prepareRemoteRequest("REMOTE_INTERNAL") carries only version and description - no credential.
        MLUpdateModelRequest request = prepareRemoteRequest("REMOTE_INTERNAL");
        transportUpdateModelAction.doExecute(task, request, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        verify(actionListener).onResponse(any(UpdateResponse.class));
        verify(mlEngine, never()).encrypt(argThat(values -> values != null && values.contains("credential_value")), any(), any());

        // The stored value must be written back, not omitted. Whether an omitted field survives depends on the
        // metadata backend: the local index client merges a partial document recursively, but the DynamoDB
        // client merges the stored source with a shallow top-level Map.putAll that replaces the whole connector
        // object, so an absent credential would be dropped there - and a REMOTE connector without one no longer
        // parses, which makes the model document unreadable and undeletable.
        Connector writtenConnector = request.getUpdateModelInput().getUpdatedConnector();
        assertNotNull("the connector must still be written", writtenConnector);
        assertEquals(
            "the stored credential must be carried through unchanged",
            Map.of("api_key", "credential_value"),
            ((AbstractConnector) writtenConnector).getCredential()
        );
    }

    /** The other half: a credential the request does supply must still be encrypted, exactly once. */
    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateInternalRemoteModel_suppliedCredentialIsStillEncrypted() throws InterruptedException, IOException {
        mockStoredInternalModel(true);
        mockModelIndexWrite(new IndexResponse(shardId, "test_model_id", 5, 2, 4, false), null);

        runSuppliedCredentialUpdate();

        verify(actionListener).onResponse(any(UpdateResponse.class));
        ArgumentCaptor<List<String>> encryptCaptor = ArgumentCaptor.forClass(List.class);
        verify(mlEngine).encrypt(encryptCaptor.capture(), any(), any());
        assertTrue(encryptCaptor.getValue().contains("brand_new_secret"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testUpdateInternalRemoteModel_suppliedCredentialReplacesStoredCredential() throws InterruptedException, IOException {
        mockStoredInternalModel(true);
        mockModelIndexWrite(new IndexResponse(shardId, "test_model_id", 5, 2, 4, false), null);

        runSuppliedCredentialUpdate();

        ArgumentCaptor<IndexRequest> indexCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(indexCaptor.capture(), isA(ActionListener.class));
        verify(client, never()).update(any(UpdateRequest.class), any());
        IndexRequest indexRequest = indexCaptor.getValue();
        assertEquals("test_model_id", indexRequest.id());
        assertEquals(3L, indexRequest.ifSeqNo());
        assertEquals(1L, indexRequest.ifPrimaryTerm());
        Map<String, Object> source = indexRequest.sourceAsMap();
        Map<String, Object> connector = (Map<String, Object>) source.get("connector");
        // Only the new, encrypted credential: the stored session_token is gone.
        assertEquals(Map.of("api_key", "mock"), connector.get("credential"));
        // Fields the update doesn't touch are kept from the stored model.
        assertEquals("stored description", source.get("description"));
        assertEquals("stored_only_value", source.get("stored_only_field"));

        ArgumentCaptor<UpdateResponse> responseCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(responseCaptor.capture());
        assertEquals(DocWriteResponse.Result.UPDATED, responseCaptor.getValue().getResult());
        assertEquals("test_model_id", responseCaptor.getValue().getId());
    }

    @Test
    public void testUpdateInternalRemoteModel_suppliedCredentialOnDeployedModelRefreshesCacheWhenPutReportsCreated()
        throws InterruptedException,
        IOException {
        mockStoredInternalModel(true);
        // Some metadata backends (DDB) report every put as created, even when it overwrites.
        mockModelIndexWrite(new IndexResponse(shardId, "test_model_id", 5, 2, 4, true), null);
        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        runSuppliedCredentialUpdate(prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED));

        verify(client).execute(eq(MLUpdateModelCacheAction.INSTANCE), any(), isA(ActionListener.class));
        ArgumentCaptor<UpdateResponse> responseCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(responseCaptor.capture());
        assertEquals(DocWriteResponse.Result.UPDATED, responseCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateInternalRemoteModel_suppliedCredentialConcurrentUpdateReturnsConflict() throws InterruptedException, IOException {
        mockStoredInternalModel(true);
        mockModelIndexWrite(null, new VersionConflictEngineException(shardId, "test_model_id", "version conflict"));

        runSuppliedCredentialUpdate();

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertEquals(RestStatus.CONFLICT, ExceptionsHelper.status(captor.getValue()));
        assertEquals("Model test_model_id was updated concurrently. Retry the update.", captor.getValue().getMessage());
    }

    @Test
    public void testUpdateInternalRemoteModel_suppliedCredentialWriteFailure() throws InterruptedException, IOException {
        mockStoredInternalModel(true);
        mockModelIndexWrite(null, new RuntimeException("index failure"));

        runSuppliedCredentialUpdate();

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        Throwable cause = captor.getValue();
        while (cause.getCause() != null && !"index failure".equals(cause.getMessage())) {
            cause = cause.getCause();
        }
        assertEquals("index failure", cause.getMessage());
    }

    @Test
    public void testUpdateInternalRemoteModel_suppliedCredentialModelDeletedBeforeWrite() throws InterruptedException, IOException {
        mockStoredInternalModel(false);

        runSuppliedCredentialUpdate();

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(captor.capture());
        assertEquals(RestStatus.NOT_FOUND, ExceptionsHelper.status(captor.getValue()));
        verify(client, never()).index(any(IndexRequest.class), any());
    }

    private void runSuppliedCredentialUpdate() throws InterruptedException {
        runSuppliedCredentialUpdate(prepareMLModel("REMOTE_INTERNAL"));
    }

    private void runSuppliedCredentialUpdate(MLModel remoteModel) throws InterruptedException {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest request = MLUpdateModelRequest
            .builder()
            .updateModelInput(
                MLUpdateModelInput
                    .builder()
                    .modelId("test_model_id")
                    .connector(
                        MLCreateConnectorInput
                            .builder()
                            .updateConnector(true)
                            .version("1")
                            .credential(Map.of("api_key", "brand_new_secret"))
                            .build()
                    )
                    .build()
            )
            .build();

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, request, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);
    }

    private void mockStoredInternalModel(boolean exists) throws IOException {
        Map<String, Object> storedSource = Map
            .of(
                "name",
                "test_name",
                "description",
                "stored description",
                "algorithm",
                "REMOTE",
                "stored_only_field",
                "stored_only_value",
                "connector",
                Map.of("name", "test", "protocol", "http", "credential", Map.of("api_key", "old_secret", "session_token", "old_token"))
            );
        BytesReference sourceBytes = BytesReference.bytes(XContentFactory.jsonBuilder().map(storedSource));
        GetResponse getResponse = new GetResponse(
            exists
                ? new GetResult(ML_MODEL_INDEX, "test_model_id", 3, 1, 2, true, sourceBytes, null, null)
                : new GetResult(ML_MODEL_INDEX, "test_model_id", UNASSIGNED_SEQ_NO, UNASSIGNED_PRIMARY_TERM, -1, false, null, null, null)
        );
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(GetRequest.class), isA(ActionListener.class));
    }

    private void mockModelIndexWrite(IndexResponse indexResponse, Exception failure) {
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            if (failure != null) {
                listener.onFailure(failure);
            } else {
                listener.onResponse(indexResponse);
            }
            return null;
        }).when(client).index(any(IndexRequest.class), isA(ActionListener.class));
    }

    @Test
    public void testUpdateInternalRemoteModelWithInternalRemoteInformationSuccess() throws InterruptedException {
        MLModel remoteModel = prepareMLModel("REMOTE_INTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_INTERNAL"), latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateHiddenRemoteModelWithRemoteInformationSuccess() throws InterruptedException {
        MLModel remoteModel = prepareMLModel("REMOTE_INTERNAL", true);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        doReturn(true).when(transportUpdateModelAction).isSuperAdminUserWrapper(clusterService, client);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_INTERNAL"), latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateHiddenRemoteModelPermissionError() {
        MLModel remoteModel = prepareMLModel("REMOTE_INTERNAL", true);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        doReturn(false).when(transportUpdateModelAction).isSuperAdminUserWrapper(clusterService, client);
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_INTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("User doesn't have privilege to perform this operation on this model", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateRemoteModelWithNoExternalConnectorFound() {
        MLModel remoteModelWithInternalConnector = prepareUnsupportedMLModel(FunctionName.REMOTE);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModelWithInternalConnector);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "This remote does not have a connector_id field, maybe it uses an internal connector.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateRemoteModelWithRemoteInformationWithConnectorAccessControlNoPermission() {
        MLModel remoteModel = prepareMLModel("REMOTE_EXTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(5);
            listener.onResponse(false);
            return null;
        }).when(connectorAccessControlHelper).validateConnectorAccess(any(), any(), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "You don't have permission to update the connector, connector id: updated_test_connector_id",
            argumentCaptor.getValue().getMessage()
        );
    }

    /**
     * Re-pointing a model at an MCP connector is the same defect as creating one from an MCP connector: the
     * connector has no predict action, so the model would only fail once something tried to use it. Reject
     * the swap instead.
     */
    @Test
    public void testUpdateRemoteModelWithNewMcpConnectorIdRejected() {
        assertNewStandAloneConnectorRejectedAsMcp(
            McpConnector
                .builder()
                .name("mcp")
                .protocol(ConnectorProtocols.MCP_SSE)
                .url("https://api.openai.com/mcp")
                .credential(Map.of("key", "value"))
                .build()
        );
    }

    /** mcp_streamable_http is a sibling of McpConnector, so the check has to be by protocol. */
    @Test
    public void testUpdateRemoteModelWithNewMcpStreamableHttpConnectorIdRejected() {
        assertNewStandAloneConnectorRejectedAsMcp(
            McpStreamableHttpConnector
                .builder()
                .name("mcp")
                .protocol(ConnectorProtocols.MCP_STREAMABLE_HTTP)
                .url("https://api.openai.com/mcp")
                .credential(Map.of("key", "value"))
                .build()
        );
    }

    /** The rejection is a property of the connector's shape, not of the MCP feature flag. */
    @Test
    public void testUpdateRemoteModelWithNewMcpConnectorIdRejectedWhenMcpFeatureEnabled() {
        when(mlFeatureEnabledSetting.isMcpConnectorEnabled()).thenReturn(true);
        assertNewStandAloneConnectorRejectedAsMcp(
            McpConnector
                .builder()
                .name("mcp")
                .protocol(ConnectorProtocols.MCP_SSE)
                .url("https://api.openai.com/mcp")
                .credential(Map.of("key", "value"))
                .build()
        );
    }

    /** A failed lookup of the incoming connector has to reach the caller unchanged. */
    @Test
    public void testUpdateRemoteModelWithNewConnectorIdLookupFailurePropagates() {
        MLModel remoteModel = prepareMLModel("REMOTE_EXTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        OpenSearchStatusException lookupFailure = new OpenSearchStatusException(
            "Failed to find connector:updated_test_connector_id",
            RestStatus.NOT_FOUND
        );
        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(2);
            listener.onFailure(lookupFailure);
            return null;
        }).when(mlModelManager).getConnector(eq("updated_test_connector_id"), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(lookupFailure, argumentCaptor.getValue());
        assertEquals(RestStatus.NOT_FOUND, ExceptionsHelper.status(argumentCaptor.getValue()));
    }

    /**
     * An inline connector's protocol can be patched in place, and Connector.update() overwrites it
     * unconditionally. Flipping it to MCP would persist a model whose connector document resolves back to
     * an MCP connector on read, leaving the model permanently unusable.
     */
    @Test
    public void testUpdateRemoteModelWithInlineConnectorProtocolChangedToMcpRejected() {
        when(mlFeatureEnabledSetting.isMcpConnectorEnabled()).thenReturn(true);
        MLModel remoteModel = prepareMLModel("REMOTE_INTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        MLUpdateModelInput updateInput = MLUpdateModelInput
            .builder()
            .modelId("test_model_id")
            .connector(MLCreateConnectorInput.builder().updateConnector(true).protocol(ConnectorProtocols.MCP_SSE).build())
            .build();

        transportUpdateModelAction
            .doExecute(task, MLUpdateModelRequest.builder().updateModelInput(updateInput).build(), actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Cannot change this model's connector to MCP protocol [mcp_sse].", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ExceptionsHelper.status(argumentCaptor.getValue()));
    }

    /**
     * updated_connector is unreachable from REST but is wire-serialized, so a transport caller can set it and
     * have it written straight into the model's connector field.
     */
    @Test
    public void testUpdateRemoteModelWithUpdatedConnectorSetToMcpRejected() {
        MLUpdateModelInput updateInput = MLUpdateModelInput
            .builder()
            .modelId("test_model_id")
            .updatedConnector(
                McpConnector
                    .builder()
                    .name("mcp")
                    .protocol(ConnectorProtocols.MCP_SSE)
                    .url("https://api.openai.com/mcp")
                    .credential(Map.of("key", "value"))
                    .build()
            )
            .build();

        transportUpdateModelAction.doExecute(task, MLUpdateModelRequest.builder().updateModelInput(updateInput).build(), actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Cannot update this model to use an MCP connector.", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ExceptionsHelper.status(argumentCaptor.getValue()));
        verify(mlModelManager, never()).getModel(any(), any(), any(), any(), isA(ActionListener.class));
    }

    /**
     * A model whose inline connector is already MCP predates the checks that refuse to attach one. Patching it
     * cannot help, and supplying actions reads getActions() on the MCP instance, which is unimplemented.
     */
    @Test
    public void testUpdateRemoteModelWithExistingMcpInlineConnectorRejected() {
        MLModel mcpBackedModel = prepareMLModel("REMOTE_INTERNAL");
        mcpBackedModel
            .setConnector(
                McpConnector
                    .builder()
                    .name("mcp")
                    .protocol(ConnectorProtocols.MCP_SSE)
                    .url("https://api.openai.com/mcp")
                    .credential(Map.of("key", "value"))
                    .build()
            );
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(mcpBackedModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_INTERNAL"), actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertTrue(argumentCaptor.getValue().getMessage().contains("it is an MCP connector"));
        assertEquals(RestStatus.BAD_REQUEST, ExceptionsHelper.status(argumentCaptor.getValue()));
    }

    private void assertNewStandAloneConnectorRejectedAsMcp(Connector newConnector) {
        MLModel remoteModel = prepareMLModel("REMOTE_EXTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(2);
            listener.onResponse(newConnector);
            return null;
        }).when(mlModelManager).getConnector(eq("updated_test_connector_id"), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Cannot update this model to use MCP connector: updated_test_connector_id", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ExceptionsHelper.status(argumentCaptor.getValue()));
    }

    @Test
    public void testUpdateRemoteModelWithRemoteInformationWithConnectorAccessControlOtherException() {
        MLModel remoteModel = prepareMLModel("REMOTE_EXTERNAL");
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(remoteModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(5);
            listener
                .onFailure(
                    new RuntimeException("Any other connector access control Exception occurred. Please check log for more details.")
                );
            return null;
        }).when(connectorAccessControlHelper).validateConnectorAccess(any(), any(), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Any other connector access control Exception occurred. Please check log for more details.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithModelAccessControlNoPermission() throws InterruptedException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(7);
            listener.onResponse(false);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(any(), any(), any(), any(), any(), any(), any(SdkClient.class), isA(ActionListener.class));

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "User doesn't have privilege to perform this operation on this model, model ID test_model_id",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithModelAccessControlOtherException() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(4);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other model access control Exception occurred during update the model. Please check log for more details."
                    )
                );
            return null;
        }).when(modelAccessControlHelper).validateModelGroupAccess(any(), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Any other model access control Exception occurred during update the model. Please check log for more details.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithRegisterToNewModelGroupModelAccessControlNoPermission() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(4);
            listener.onResponse(false);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(any(), eq("updated_test_model_group_id"), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "User Doesn't have privilege to re-link this model to the target model group due to no access to the target model group with model group ID updated_test_model_group_id",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithRegisterToNewModelGroupModelAccessControlOtherException() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(4);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other model access control Exception occurred during re-linking the model group. Please check log for more details."
                    )
                );
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(any(), eq("updated_test_model_group_id"), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Any other model access control Exception occurred during re-linking the model group. Please check log for more details.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithRegisterToNewModelGroupNotFound() {
        doAnswer(invocation -> {
            ActionListener<MLModelGroup> listener = invocation.getArgument(2);
            listener.onFailure(new MLResourceNotFoundException("Model group not found with MODEL_GROUP_ID: updated_test_model_group_id"));
            return null;
        }).when(mlModelGroupManager).getModelGroupResponse(eq(sdkClient), eq("updated_test_model_group_id"), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Failed to find the model group with the provided model group id in the update model input, MODEL_GROUP_ID: updated_test_model_group_id",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithModelNotFound() {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(null);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to find model to update with the provided model id: test_model_id", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateModelWithGetModelFailurePropagated() {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener
                .onFailure(
                    new IllegalArgumentException("Space type must be provided in additional_config for remote text embedding model")
                );
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Space type must be provided in additional_config for remote text embedding model",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelWithFunctionNameFieldNotFound() {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(mlModelWithNullFunctionName);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
    }

    @Test
    public void testUpdateLocalModelWithExternalRemoteInformation() {
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Trying to update the connector or connector_id field on a local model.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testRetryConnectorWhenNotProvidedInRequestBody() {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));
        testUpdateModelCacheModel.setConnector(null);
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_INTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Cannot update connector settings for this model. The model was created with a connector_id and does not have an inline connector.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateLocalModelWithInternalRemoteInformation() {
        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_INTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Trying to update the connector or connector_id field on a local model.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateLocalModelWithUnsupportedFunction() {
        MLModel localModelWithUnsupportedFunction = prepareUnsupportedMLModel(FunctionName.KMEANS);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(localModelWithUnsupportedFunction);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, prepareRemoteRequest("REMOTE_EXTERNAL"), actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("The function category KMEANS is not supported at this time.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateRequestDocIOException() throws IOException, InterruptedException {
        doReturn(mockUpdateModelInput).when(mockUpdateModelRequest).getUpdateModelInput();
        doReturn("mockId").when(mockUpdateModelInput).getModelId();

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(mockModel);
            return null;
        }).when(mlModelManager).getModel(eq("mockId"), any(), any(), any(), isA(ActionListener.class));

        doReturn("test_model_group_id").when(mockModel).getModelGroupId();
        doReturn(FunctionName.TEXT_EMBEDDING).when(mockModel).getAlgorithm();
        doReturn(MLModelState.REGISTERED).when(mockModel).getModelState();

        doThrow(new IOException("Exception occurred during building update request.")).when(mockUpdateModelInput).toXContent(any(), any());

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, mockUpdateModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to parse data object to update in index .plugins-ml-model", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateRequestDocInRegisterToNewModelGroupIOException() throws IOException, InterruptedException {
        doReturn(mockUpdateModelInput).when(mockUpdateModelRequest).getUpdateModelInput();
        doReturn("mockId").when(mockUpdateModelInput).getModelId();

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(mockModel);
            return null;
        }).when(mlModelManager).getModel(eq("mockId"), any(), any(), any(), isA(ActionListener.class));

        doReturn("test_model_group_id").when(mockModel).getModelGroupId();
        doReturn(FunctionName.TEXT_EMBEDDING).when(mockModel).getAlgorithm();
        doReturn(MLModelState.REGISTERED).when(mockModel).getModelState();

        doReturn("mockUpdateModelGroupId").when(mockUpdateModelInput).getModelGroupId();

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(46);
            listener.onResponse(true);
            return null;
        })
            .when(modelAccessControlHelper)
            .validateModelGroupAccess(
                any(),
                any(),
                any(),
                eq("mockUpdateModelGroupId"),
                any(),
                any(),
                eq(sdkClient),
                isA(ActionListener.class)
            );

        MLModelGroup modelGroup = MLModelGroup
            .builder()
            .modelGroupId("updated_test_model_group_id")
            .name("test")
            .description("this is test group")
            .latestVersion(1)
            .backendRoles(Arrays.asList("role1", "role2"))
            .owner(new User())
            .access(AccessMode.PUBLIC.name())
            .build();

        GetResponse getResponse = prepareGetResponse(modelGroup);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(2);
            listener.onResponse(getResponse);
            return null;
        }).when(mlModelGroupManager).getModelGroupResponse(eq(sdkClient), eq("mockUpdateModelGroupId"), isA(ActionListener.class));

        doThrow(new IOException("Exception occurred during building update request.")).when(mockUpdateModelInput).toXContent(any(), any());

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, mockUpdateModelRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to parse data object to update in index .plugins-ml-model", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testGetUpdateResponseListenerWithVersionBumpWrongStatus() throws InterruptedException {
        UpdateResponse updateWrongResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.CREATED);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(updateWrongResponse);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateWrongResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateWrongResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testGetUpdateResponseListenerWithVersionBumpOtherException() throws InterruptedException {
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details."
                    )
                );
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to update data object in index .plugins-ml-model-group", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testGetUpdateResponseListenerWithNullUpdateResponse() throws InterruptedException {
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(null);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to update ML model: test_model_id", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testGetUpdateResponseListenerWrongStatus() throws InterruptedException {
        UpdateResponse updateWrongResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.CREATED);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(updateWrongResponse);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));
        updateLocalModelRequest.getUpdateModelInput().setModelGroupId(null);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateWrongResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateWrongResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testGetUpdateResponseListenerOtherException() throws InterruptedException {
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details."
                    )
                );
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));
        updateLocalModelRequest.getUpdateModelInput().setModelGroupId(null);
        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to update data object in index .plugins-ml-model", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateModelStateDeployingException() {
        MLModel testDeployingModel = prepareMLModel("TEXT_EMBEDDING", MLModelState.DEPLOYING);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testDeployingModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Model is deploying. Please wait for the model to complete deployment. model ID test_model_id",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelStateLoadingException() {
        MLModel testDeployingModel = prepareMLModel("TEXT_EMBEDDING", MLModelState.LOADING);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testDeployingModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        transportUpdateModelAction.doExecute(task, updateLocalModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Model is deploying. Please wait for the model to complete deployment. model ID test_model_id",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelCacheModelStateDeployedSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelWithBatchInferenceConfigTriggersCacheUpdate() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest request = prepareRemoteRequest("REMOTE_INTERNAL");
        request.getUpdateModelInput().setModelGroupId(null);
        request.getUpdateModelInput().setConnector(null);
        request.getUpdateModelInput().setBatchInferenceConfig(BatchInferenceConfig.builder().maxItemsPerRequest(96).build());

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, request, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        verify(client).execute(eq(MLUpdateModelCacheAction.INSTANCE), any(), isA(ActionListener.class));
    }

    @Test
    public void testUpdateModelCacheModelWithIsModelEnabledSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);
        testUpdateModelCacheRequest.getUpdateModelInput().setConnector(null);
        testUpdateModelCacheRequest.getUpdateModelInput().setIsEnabled(true);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelWithoutUpdateConnectorWithRateLimiterSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLRateLimiter rateLimiter = MLRateLimiter.builder().limit("1").unit(TimeUnit.MILLISECONDS).build();
        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);
        testUpdateModelCacheRequest.getUpdateModelInput().setRateLimiter(rateLimiter);
        testUpdateModelCacheRequest.getUpdateModelInput().setConnector(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelWithRateLimiterSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLRateLimiter rateLimiter = MLRateLimiter.builder().limit("1").unit(TimeUnit.MILLISECONDS).build();
        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);
        testUpdateModelCacheRequest.getUpdateModelInput().setRateLimiter(rateLimiter);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelWithPartialRateLimiterSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        MLRateLimiter rateLimiter = MLRateLimiter.builder().limit("1").build();
        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);
        testUpdateModelCacheRequest.getUpdateModelInput().setRateLimiter(rateLimiter);
        testUpdateModelCacheRequest.getUpdateModelInput().setConnector(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelWithUnitOnly_StoredZeroLimit_IsRejected() throws InterruptedException {
        // A model saved with a zero limit before limits were checked; it has no unit, so it was never applied.
        MLModel storedModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED)
            .toBuilder()
            .rateLimiter(MLRateLimiter.builder().limit("0").build())
            .build();
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(storedModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest request = prepareRemoteRequest("REMOTE_INTERNAL");
        request.getUpdateModelInput().setModelGroupId(null);
        request.getUpdateModelInput().setConnector(null);
        request.getUpdateModelInput().setRateLimiter(MLRateLimiter.builder().unit(TimeUnit.SECONDS).build());

        CountDownLatch latch = new CountDownLatch(1);
        transportUpdateModelAction.doExecute(task, request, new LatchedActionListener<>(actionListener, latch));
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(failure.capture());
        assertEquals("Limit field must be a positive number.", failure.getValue().getMessage());
        verify(client, never()).update(any(), any());
    }

    @Test
    public void testUpdateModelWithUnitOnly_StoredValidLimit_Succeeds() throws InterruptedException {
        // A unit-only update merges into a stored valid limit, so the check must not reject it
        MLModel storedModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED)
            .toBuilder()
            .rateLimiter(MLRateLimiter.builder().limit("1").unit(TimeUnit.SECONDS).build())
            .build();
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(storedModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest request = prepareRemoteRequest("REMOTE_INTERNAL");
        request.getUpdateModelInput().setModelGroupId(null);
        request.getUpdateModelInput().setConnector(null);
        request.getUpdateModelInput().setRateLimiter(MLRateLimiter.builder().unit(TimeUnit.MINUTES).build());

        CountDownLatch latch = new CountDownLatch(1);
        transportUpdateModelAction.doExecute(task, request, new LatchedActionListener<>(actionListener, latch));
        latch.await(500, TimeUnit.MILLISECONDS);

        verify(client).update(any(), any());
        verify(actionListener).onResponse(any(UpdateResponse.class));
    }

    @Test
    public void testUpdateModelWithoutRateLimiter_StoredZeroLimit_Succeeds() throws InterruptedException {
        MLModel storedModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED)
            .toBuilder()
            .rateLimiter(MLRateLimiter.builder().limit("0").build())
            .build();
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(storedModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest request = prepareRemoteRequest("REMOTE_INTERNAL");
        request.getUpdateModelInput().setModelGroupId(null);
        request.getUpdateModelInput().setConnector(null);
        request.getUpdateModelInput().setRateLimiter(null);

        CountDownLatch latch = new CountDownLatch(1);
        transportUpdateModelAction.doExecute(task, request, new LatchedActionListener<>(actionListener, latch));
        latch.await(500, TimeUnit.MILLISECONDS);

        verify(actionListener).onResponse(any(UpdateResponse.class));
    }

    @Test
    public void testUpdateModelCacheModelWithPartialRateLimiterSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLRateLimiter rateLimiter = MLRateLimiter.builder().limit("1").build();
        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);
        testUpdateModelCacheRequest.getUpdateModelInput().setRateLimiter(rateLimiter);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheUpdateResponseListenerWithNullUpdateResponse() {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(3);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(null);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));
        when(updateModelCacheNodesResponse.failures()).thenReturn(null);

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Trying to update the connector or connector_id field on a local model.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateModelCacheModelWithUndeploySuccessEmptyFailures() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));
        when(updateModelCacheNodesResponse.failures()).thenReturn(new ArrayList<>());

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateControllerWithUndeploySuccessPartiallyFailures() throws InterruptedException {
        List<FailedNodeException> failures = List
            .of(new FailedNodeException("foo1", "Undeploy failed.", new RuntimeException("Exception occurred.")));

        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));
        when(updateModelCacheNodesResponse.failures()).thenReturn(failures);

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Successfully update ML model index with model ID test_model_id but update model cache was failed on following nodes [foo1], please retry or redeploy model manually.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateControllerWithUndeployNullResponse() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(null);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Successfully update ML model index with model ID test_model_id but update model cache was failed on following nodes [foo1, foo2], please retry or redeploy model manually.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateControllerWithUndeployOtherException() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> actionListener = invocation.getArgument(2);
            actionListener.onFailure(new RuntimeException("Exception occurred. Please check log for more details."));
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Exception occurred. Please check log for more details.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateModelCacheModelStateDeployedWrongStatus() throws InterruptedException {
        // Prepare a deployed MLModel with REMOTE_INTERNAL configuration
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);

        // Mock the update response with a CREATED status (simulating the wrong status)
        UpdateResponse updateWrongResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.CREATED);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(updateWrongResponse);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        // Mock fetching the model successfully
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        // Mock cache update response
        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        // Prepare the update request
        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        // Execute the transport action
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, actionListener);

        // Verify that onFailure was NOT invoked and onResponse was called instead
        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());

        // Validate the captured response
        UpdateResponse capturedResponse = argumentCaptor.getValue();
        assertEquals(updateWrongResponse.getId(), capturedResponse.getId());
        assertEquals(updateWrongResponse.getResult(), capturedResponse.getResult());
    }

    @Test
    public void testUpdateModelCacheModelStateDeployedUpdateModelCacheException() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details."
                    )
                );
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelCacheModelRegisterToNewModelGroupSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelRegisterToNewModelGroupWrongStatus() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        UpdateResponse updateWrongResponse = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.CREATED);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(updateWrongResponse);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");

        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, actionListener);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateWrongResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateWrongResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelRegisterToNewModelGroupUpdateModelCacheException() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details."
                    )
                );
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details.",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Test
    public void testUpdateModelCacheModelRegisterToNewModelGroupUpdateException() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener
                .onFailure(
                    new RuntimeException(
                        "Any other Exception occurred during running getUpdateResponseListener. Please check log for more details."
                    )
                );
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(3);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, actionListener);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Trying to update the connector or connector_id field on a local model.", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testUpdateModelCacheModelStateLoadedSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.LOADED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelStatePartiallyDeployedSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.PARTIALLY_DEPLOYED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    @Test
    public void testUpdateModelCacheModelStatePartiallyLoadedSuccess() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.PARTIALLY_LOADED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<MLUpdateModelCacheNodesResponse> listener = invocation.getArgument(2);
            listener.onResponse(updateModelCacheNodesResponse);
            return null;
        }).when(client).execute(any(), any(), isA(ActionListener.class));

        MLUpdateModelRequest testUpdateModelCacheRequest = prepareRemoteRequest("REMOTE_INTERNAL");
        testUpdateModelCacheRequest.getUpdateModelInput().setModelGroupId(null);

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, testUpdateModelCacheRequest, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<UpdateResponse> argumentCaptor = ArgumentCaptor.forClass(UpdateResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
        assertEquals(updateResponse.getId(), argumentCaptor.getValue().getId());
        assertEquals(updateResponse.getResult(), argumentCaptor.getValue().getResult());
    }

    // TODO: Add UT to make sure that version incremented successfully.
    /**
     * A model's inline connector can have its protocol changed here, so the feature-flag gate has to apply on
     * this path too - otherwise a disabled protocol is reachable by updating a model instead of a connector.
     */
    @Test
    public void testUpdateRemoteModelWithInlineConnectorGatedProtocolRejected() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.REGISTERED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        when(mlFeatureEnabledSetting.isVertexAIConnectorEnabled()).thenReturn(false);

        MLUpdateModelRequest request = MLUpdateModelRequest
            .builder()
            .updateModelInput(
                MLUpdateModelInput
                    .builder()
                    .modelId("test_model_id")
                    .connector(MLCreateConnectorInput.builder().updateConnector(true).protocol(ConnectorProtocols.GOOGLE_CLOUD).build())
                    .build()
            )
            .build();

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, request, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(ML_COMMONS_VERTEXAI_CONNECTOR_DISABLED_MESSAGE, argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.FORBIDDEN, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
    }

    @Test
    public void testUpdateRemoteModelWithInlineConnectorGatedMcpStreamableProtocolRejected() throws InterruptedException {
        MLModel testUpdateModelCacheModel = prepareMLModel("REMOTE_INTERNAL", MLModelState.REGISTERED);
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(testUpdateModelCacheModel);
            return null;
        }).when(mlModelManager).getModel(eq("test_model_id"), any(), any(), any(), isA(ActionListener.class));
        when(mlFeatureEnabledSetting.isMcpConnectorEnabled()).thenReturn(false);

        MLUpdateModelRequest request = MLUpdateModelRequest
            .builder()
            .updateModelInput(
                MLUpdateModelInput
                    .builder()
                    .modelId("test_model_id")
                    .connector(
                        MLCreateConnectorInput.builder().updateConnector(true).protocol(ConnectorProtocols.MCP_STREAMABLE_HTTP).build()
                    )
                    .build()
            )
            .build();

        CountDownLatch latch = new CountDownLatch(1);
        LatchedActionListener<UpdateResponse> latchedActionListener = new LatchedActionListener<>(actionListener, latch);
        transportUpdateModelAction.doExecute(task, request, latchedActionListener);
        latch.await(500, TimeUnit.MILLISECONDS);

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(ML_COMMONS_MCP_CONNECTOR_DISABLED_MESSAGE, argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.FORBIDDEN, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
    }

    private MLModel prepareMLModel(String functionName, MLModelState modelState, boolean isHidden) throws IllegalArgumentException {
        MLModel mlModel;
        switch (functionName) {
            case "TEXT_EMBEDDING":
                mlModel = MLModel
                    .builder()
                    .name("test_name")
                    .modelId("test_model_id")
                    .modelGroupId("test_model_group_id")
                    .description("test_description")
                    .modelState(modelState)
                    .algorithm(FunctionName.TEXT_EMBEDDING)
                    .isHidden(isHidden)
                    .build();
                return mlModel;
            case "REMOTE_EXTERNAL":
                mlModel = MLModel
                    .builder()
                    .name("test_name")
                    .tenantId("_tenant_id")
                    .modelId("test_model_id")
                    .modelGroupId("test_model_group_id")
                    .description("test_description")
                    .modelState(modelState)
                    .algorithm(FunctionName.REMOTE)
                    .connectorId("test_connector_id")
                    .isHidden(isHidden)
                    .build();
                return mlModel;
            case "REMOTE_INTERNAL":
                mlModel = MLModel
                    .builder()
                    .name("test_name")
                    .modelId("test_model_id")
                    .modelGroupId("test_model_group_id")
                    .description("test_description")
                    .modelState(modelState)
                    .algorithm(FunctionName.REMOTE)
                    .connector(testConnector)
                    .isHidden(isHidden)
                    .build();
                return mlModel;
            default:
                throw new IllegalArgumentException("Please choose from TEXT_EMBEDDING, REMOTE_EXTERNAL, or REMOTE_INTERNAL");
        }
    }

    private MLModel prepareMLModel(String functionName, MLModelState modelState) throws IllegalArgumentException {
        return prepareMLModel(functionName, modelState, false);
    }

    private MLModel prepareMLModel(String functionName, boolean isHidden) throws IllegalArgumentException {
        return prepareMLModel(functionName, MLModelState.REGISTERED, isHidden);
    }

    private MLModel prepareMLModel(String functionName) throws IllegalArgumentException {
        return prepareMLModel(functionName, MLModelState.REGISTERED, false);
    }

    private MLModel prepareUnsupportedMLModel(FunctionName unsupportedCase) throws IllegalArgumentException {
        MLModel mlModel;
        switch (unsupportedCase) {
            case REMOTE:
                mlModel = MLModel
                    .builder()
                    .name("test_name")
                    .modelId("test_model_id")
                    .modelGroupId("test_model_group_id")
                    .description("test_description")
                    .modelState(MLModelState.REGISTERED)
                    .algorithm(FunctionName.REMOTE)
                    .connector(HttpConnector.builder().name("test_connector").protocol("http").build())
                    .build();
                return mlModel;
            case KMEANS:
                mlModel = MLModel
                    .builder()
                    .name("test_name")
                    .modelId("test_model_id")
                    .modelGroupId("test_model_group_id")
                    .modelState(MLModelState.REGISTERED)
                    .algorithm(FunctionName.KMEANS)
                    .build();
                return mlModel;
            default:
                throw new IllegalArgumentException("Please choose from FunctionName.REMOTE and FunctionName.KMEANS");
        }
    }

    private MLUpdateModelRequest prepareRemoteRequest(String remoteRequestType) throws IllegalArgumentException {
        MLUpdateModelInput updateRemoteModelInput;
        switch (remoteRequestType) {
            case "REMOTE_EXTERNAL":
                updateRemoteModelInput = MLUpdateModelInput
                    .builder()
                    .modelId("test_model_id")
                    .name("updated_test_name")
                    .description("updated_test_description")
                    .modelGroupId("updated_test_model_group_id")
                    .connectorId("updated_test_connector_id")
                    .build();
                return MLUpdateModelRequest.builder().updateModelInput(updateRemoteModelInput).build();
            case "REMOTE_INTERNAL":
                MLCreateConnectorInput updateContent = MLCreateConnectorInput
                    .builder()
                    .updateConnector(true)
                    .version("1")
                    .description("updated description")
                    .build();
                updateRemoteModelInput = MLUpdateModelInput
                    .builder()
                    .modelId("test_model_id")
                    .name("updated_test_name")
                    .description("updated_test_description")
                    .modelGroupId("updated_test_model_group_id")
                    .connector(updateContent)
                    .build();
                return MLUpdateModelRequest.builder().updateModelInput(updateRemoteModelInput).build();
            default:
                throw new IllegalArgumentException("Please choose from REMOTE_EXTERNAL or REMOTE_INTERNAL");
        }
    }

    private GetResponse prepareGetResponse(MLModelGroup mlModelGroup) throws IOException {
        XContentBuilder content = mlModelGroup.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult("indexName", "111", 111l, 111l, 111l, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }

    @Ignore
    @Test
    public void testUpdateModelStatePartiallyLoadedException() {
        doReturn(mockUpdateModelInput).when(mockUpdateModelRequest).getUpdateModelInput();
        doReturn("mockId").when(mockUpdateModelInput).getModelId();

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(mockModel);
            return null;
        }).when(mlModelManager).getModel(eq("mockId"), anyString(), any(), any(), isA(ActionListener.class));

        doReturn("test_model_group_id").when(mockModel).getModelGroupId();
        doReturn(FunctionName.TEXT_EMBEDDING).when(mockModel).getAlgorithm();
        doReturn(MLModelState.PARTIALLY_LOADED).when(mockModel).getModelState();

        transportUpdateModelAction.doExecute(task, mockUpdateModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "ML Model mockId is in deploying or deployed state, please undeploy the models first!",
            argumentCaptor.getValue().getMessage()
        );
    }

    @Ignore
    @Test
    public void testUpdateModelStatePartiallyDeployedException() {
        doReturn(mockUpdateModelInput).when(mockUpdateModelRequest).getUpdateModelInput();
        doReturn("mockId").when(mockUpdateModelInput).getModelId();

        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(4);
            listener.onResponse(mockModel);
            return null;
        }).when(mlModelManager).getModel(eq("mockId"), anyString(), any(), any(), isA(ActionListener.class));

        doReturn("test_model_group_id").when(mockModel).getModelGroupId();
        doReturn(FunctionName.TEXT_EMBEDDING).when(mockModel).getAlgorithm();
        doReturn(MLModelState.PARTIALLY_DEPLOYED).when(mockModel).getModelState();

        transportUpdateModelAction.doExecute(task, mockUpdateModelRequest, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals(
            "ML Model mockId is in deploying or deployed state, please undeploy the models first!",
            argumentCaptor.getValue().getMessage()
        );
    }
}
