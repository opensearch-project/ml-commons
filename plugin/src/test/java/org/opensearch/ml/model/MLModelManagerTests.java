/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.model;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.cluster.node.DiscoveryNodeRole.CLUSTER_MANAGER_ROLE;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.MLTask.FUNCTION_NAME_FIELD;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_BATCH_INGESTION_BULK_SIZE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_CONNECTOR_RESTRICTED_IP_PATTERNS;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MAX_BATCH_INFERENCE_TASKS;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MAX_BATCH_INGESTION_TASKS;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MAX_DEPLOY_MODEL_TASKS_PER_NODE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MAX_MODELS_PER_NODE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MAX_REGISTER_MODEL_TASKS_PER_NODE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MONITORING_REQUEST_COUNT;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_PRIVATE_ENDPOINTS_REGEX;
import static org.opensearch.ml.engine.ModelHelper.CHUNK_FILES;
import static org.opensearch.ml.engine.ModelHelper.MODEL_FILE_HASH;
import static org.opensearch.ml.engine.ModelHelper.MODEL_SIZE_IN_BYTES;
import static org.opensearch.ml.engine.algorithms.remote.RemoteModel.CONNECTOR_RESTRICTED_IP_PATTERNS;
import static org.opensearch.ml.engine.algorithms.remote.RemoteModel.CONNECTOR_TRUSTED_PRIVATE_ENDPOINTS;
import static org.opensearch.ml.engine.algorithms.remote.RemoteModel.GUARDRAILS;
import static org.opensearch.ml.engine.algorithms.remote.RemoteModel.LEGACY_ACTION_URL_ORIGIN_ENABLED;
import static org.opensearch.ml.model.MLModelManager.TIMEOUT_IN_MILLIS;
import static org.opensearch.ml.plugin.MachineLearningPlugin.DEPLOY_THREAD_POOL;
import static org.opensearch.ml.plugin.MachineLearningPlugin.REGISTER_THREAD_POOL;
import static org.opensearch.ml.plugin.MachineLearningPlugin.REMOTE_PREDICT_THREAD_POOL;
import static org.opensearch.ml.utils.MockHelper.mock_MLIndicesHandler_initModelIndex;
import static org.opensearch.ml.utils.MockHelper.mock_MLIndicesHandler_initModelIndex_failure;
import static org.opensearch.ml.utils.MockHelper.mock_client_ThreadContext;
import static org.opensearch.ml.utils.MockHelper.mock_client_ThreadContext_Exception;
import static org.opensearch.ml.utils.MockHelper.mock_client_get_NotExist;
import static org.opensearch.ml.utils.MockHelper.mock_client_get_failure;
import static org.opensearch.ml.utils.MockHelper.mock_client_index;
import static org.opensearch.ml.utils.MockHelper.mock_client_index_failure;
import static org.opensearch.ml.utils.MockHelper.mock_client_update;
import static org.opensearch.ml.utils.MockHelper.mock_client_update_failure;
import static org.opensearch.ml.utils.MockHelper.mock_threadpool;
import static org.opensearch.ml.utils.TestHelper.clusterSetting;
import static org.opensearch.ml.utils.TestHelper.copyFile;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivilegedActionException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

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
import org.opensearch.action.DocWriteRequest;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.delete.DeleteRequest;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.node.DiscoveryNode;
import org.opensearch.cluster.service.ClusterApplierService;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.AbstractRunnable;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.commons.ConfigConstants;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.breaker.CircuitBreaker;
import org.opensearch.core.common.breaker.CircuitBreakingException;
import org.opensearch.core.common.bytes.BytesArray;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.common.transport.TransportAddress;
import org.opensearch.core.concurrency.OpenSearchRejectedExecutionException;
import org.opensearch.core.index.shard.ShardId;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.engine.VersionConflictEngineException;
import org.opensearch.index.get.GetResult;
import org.opensearch.index.seqno.SequenceNumbers;
import org.opensearch.ml.breaker.MLCircuitBreakerService;
import org.opensearch.ml.breaker.ThresholdCircuitBreaker;
import org.opensearch.ml.cluster.DiscoveryNodeHelper;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.MLModelGroup;
import org.opensearch.ml.common.MLTask;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.common.MLTaskType;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.connector.McpConnector;
import org.opensearch.ml.common.controller.MLRateLimiter;
import org.opensearch.ml.common.dataset.MLInputDataType;
import org.opensearch.ml.common.exception.MLException;
import org.opensearch.ml.common.exception.MLLimitExceededException;
import org.opensearch.ml.common.model.BatchInferenceConfig;
import org.opensearch.ml.common.model.Guardrails;
import org.opensearch.ml.common.model.LocalRegexGuardrail;
import org.opensearch.ml.common.model.MLModelConfig;
import org.opensearch.ml.common.model.MLModelFormat;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.model.MetricsCorrelationModelConfig;
import org.opensearch.ml.common.model.TextEmbeddingModelConfig;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.deploy.MLDeployModelAction;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;
import org.opensearch.ml.common.transport.register.MLRegisterModelResponse;
import org.opensearch.ml.common.transport.upload_chunk.MLRegisterModelMetaInput;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.engine.MLExecutable;
import org.opensearch.ml.engine.ModelHelper;
import org.opensearch.ml.engine.Predictable;
import org.opensearch.ml.engine.algorithms.DLModel;
import org.opensearch.ml.engine.algorithms.text_embedding.TextEmbeddingDenseModel;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.encryptor.EncryptorImpl;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.stats.ActionName;
import org.opensearch.ml.stats.MLActionLevelStat;
import org.opensearch.ml.stats.MLNodeLevelStat;
import org.opensearch.ml.stats.MLStat;
import org.opensearch.ml.stats.MLStats;
import org.opensearch.ml.stats.suppliers.CounterSupplier;
import org.opensearch.ml.task.MLTaskManager;
import org.opensearch.remote.metadata.client.PutDataObjectRequest;
import org.opensearch.remote.metadata.client.PutDataObjectResponse;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.script.ScriptService;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;

public class MLModelManagerTests extends OpenSearchTestCase {

    @Rule
    public ExpectedException expectedEx = ExpectedException.none();

    private ClusterService clusterService;
    @Mock
    private Client client;
    private SdkClient sdkClient;
    @Mock
    private ThreadPool threadPool;
    private NamedXContentRegistry xContentRegistry;
    @Mock
    private ModelHelper modelHelper;
    private Settings settings;
    private MLStats mlStats;
    @Mock
    private MLCircuitBreakerService mlCircuitBreakerService;
    @Mock
    private MLIndicesHandler mlIndicesHandler;
    @Mock
    private MLTaskManager mlTaskManager;

    private MLModelManager modelManager;
    private MLModelFormat modelFormat;
    private String modelName;
    private String version;
    private MLRegisterModelInput registerModelInput;
    private MLTask mlTask;
    @Mock
    private ExecutorService taskExecutorService;
    private ThreadContext threadContext;
    private String modelId;
    private String modelContentHashValue;
    private String url;
    private String chunk0;
    private String chunk1;
    private MLModel model;
    private MLModel modelChunk0;
    private MLModel modelChunk1;
    private Long modelContentSize;
    @Mock
    private MLModelCacheHelper modelCacheHelper;
    private Encryptor encryptor;
    private MLEngine mlEngine;
    @Mock
    ThresholdCircuitBreaker thresholdCircuitBreaker;
    @Mock
    DiscoveryNodeHelper nodeHelper;
    @Mock
    private ActionListener<String> actionListener;
    @Mock
    private ScriptService scriptService;

    @Mock
    ClusterApplierService clusterApplierService;
    @Mock
    MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Before
    public void setup() throws URISyntaxException {
        String masterKey = "m+dWmfmnNRiNlOdej/QelEkvMTyH//frS2TBeS2BP4w=";
        MockitoAnnotations.openMocks(this);
        encryptor = new EncryptorImpl(null, masterKey);
        mlEngine = spy(new MLEngine(Path.of("/tmp/test" + randomAlphaOfLength(10)), encryptor));
        settings = Settings.builder().put(ML_COMMONS_MAX_MODELS_PER_NODE.getKey(), 10).build();
        settings = Settings.builder().put(ML_COMMONS_MAX_REGISTER_MODEL_TASKS_PER_NODE.getKey(), 10).build();
        settings = Settings.builder().put(ML_COMMONS_MONITORING_REQUEST_COUNT.getKey(), 10).build();
        settings = Settings.builder().put(ML_COMMONS_MAX_DEPLOY_MODEL_TASKS_PER_NODE.getKey(), 10).build();
        settings = Settings.builder().put(ML_COMMONS_MAX_BATCH_INFERENCE_TASKS.getKey(), 10).build();
        settings = Settings.builder().put(ML_COMMONS_MAX_BATCH_INGESTION_TASKS.getKey(), 10).build();
        settings = Settings.builder().put(ML_COMMONS_BATCH_INGESTION_BULK_SIZE.getKey(), 100).build();
        settings = Settings
            .builder()
            .putList(ML_COMMONS_TRUSTED_CONNECTOR_PRIVATE_ENDPOINTS_REGEX.getKey(), Collections.emptyList())
            .build();
        settings = Settings.builder().putList(ML_COMMONS_CONNECTOR_RESTRICTED_IP_PATTERNS.getKey(), Collections.emptyList()).build();
        ClusterSettings clusterSettings = clusterSetting(
            settings,
            ML_COMMONS_MAX_MODELS_PER_NODE,
            ML_COMMONS_MAX_REGISTER_MODEL_TASKS_PER_NODE,
            ML_COMMONS_MONITORING_REQUEST_COUNT,
            ML_COMMONS_MAX_DEPLOY_MODEL_TASKS_PER_NODE,
            ML_COMMONS_MAX_BATCH_INFERENCE_TASKS,
            ML_COMMONS_MAX_BATCH_INGESTION_TASKS,
            ML_COMMONS_BATCH_INGESTION_BULK_SIZE,
            ML_COMMONS_TRUSTED_CONNECTOR_PRIVATE_ENDPOINTS_REGEX,
            ML_COMMONS_CONNECTOR_RESTRICTED_IP_PATTERNS
        );
        clusterService = spy(new ClusterService(settings, clusterSettings, null, clusterApplierService));
        xContentRegistry = NamedXContentRegistry.EMPTY;
        sdkClient = SdkClientFactory.createSdkClient(client, NamedXContentRegistry.EMPTY, Collections.emptyMap());
        modelName = "model_name1";
        modelId = randomAlphaOfLength(10);
        modelContentHashValue = "c446f747520bcc6af053813cb1e8d34944a7c4686bbb405aeaa23883b5a806c8";
        version = "1";
        url = "http://testurl";
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        modelFormat = MLModelFormat.TORCH_SCRIPT;
        registerModelInput = MLRegisterModelInput
            .builder()
            .modelName(modelName)
            .version(version)
            .modelGroupId("modelGroupId")
            .functionName(FunctionName.TEXT_EMBEDDING)
            .modelFormat(modelFormat)
            .modelConfig(modelConfig)
            .url(url)
            .isHidden(false)
            .build();

        Map<Enum, MLStat<?>> stats = new ConcurrentHashMap<>();
        // node level stats
        stats.put(MLNodeLevelStat.ML_EXECUTING_TASK_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_REQUEST_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_FAILURE_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT, new MLStat<>(false, new CounterSupplier()));
        stats.put(MLNodeLevelStat.ML_CIRCUIT_BREAKER_TRIGGER_COUNT, new MLStat<>(false, new CounterSupplier()));
        this.mlStats = spy(new MLStats(stats));

        mlTask = MLTask
            .builder()
            .taskId("taskId1")
            .modelId("modelId1")
            .taskType(MLTaskType.REGISTER_MODEL)
            .functionName(FunctionName.TEXT_EMBEDDING)
            .state(MLTaskState.CREATED)
            .inputType(MLInputDataType.TEXT_DOCS)
            .build();

        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(taskExecutorService).execute(any());

        threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(mlFeatureEnabledSetting.isControllerEnabled()).thenReturn(true);
        when(mlFeatureEnabledSetting.isConnectorPrivateIpEnabled()).thenReturn(false);

        modelManager = spy(
            new MLModelManager(
                clusterService,
                scriptService,
                client,
                sdkClient,
                threadPool,
                xContentRegistry,
                modelHelper,
                settings,
                mlStats,
                mlCircuitBreakerService,
                mlIndicesHandler,
                mlTaskManager,
                modelCacheHelper,
                mlEngine,
                nodeHelper,
                mlFeatureEnabledSetting
            )
        );

        chunk0 = getClass().getResource("chunk/0").toURI().getPath();
        chunk1 = getClass().getResource("chunk/1").toURI().getPath();

        modelContentSize = 1000L;
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.REGISTERED)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        modelChunk0 = model.toBuilder().content(Base64.getEncoder().encodeToString("test chunk1".getBytes(StandardCharsets.UTF_8))).build();
        modelChunk1 = model.toBuilder().content(Base64.getEncoder().encodeToString("test chunk2".getBytes(StandardCharsets.UTF_8))).build();

        GetResponse getResponse = mock(GetResponse.class);
        when(getResponse.isExists()).thenReturn(true);
        Map<String, Object> sourceMap = new HashMap<>();
        sourceMap.put("latest_version", 0);
        when(getResponse.getSourceAsMap()).thenReturn(sourceMap);
        doAnswer(invocation -> {
            ActionListener<GetResponse> getResponseActionListener = invocation.getArgument(1);
            getResponseActionListener.onResponse(getResponse);
            return null;
        }).when(client).get(any(GetRequest.class), isA(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<Void> updateActionListener = invocation.getArgument(1);
            updateActionListener.onResponse(null);
            return null;
        }).when(client).update(any(UpdateRequest.class), isA(ActionListener.class));
    }

    @Test
    public void testRegisterMLModel_ExceedMaxRunningTask() {
        String error = "exceed max running task limit";
        doThrow(new MLLimitExceededException(error)).when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        expectedEx.expect(MLException.class);
        expectedEx.expectMessage(error);
        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
    }

    public void testRegisterMLModel_CircuitBreakerOpen() {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(thresholdCircuitBreaker);
        when(thresholdCircuitBreaker.getName()).thenReturn("Disk Circuit Breaker");
        when(thresholdCircuitBreaker.getThreshold()).thenReturn(87);
        expectedEx.expect(CircuitBreakingException.class);
        expectedEx.expectMessage("Disk Circuit Breaker is open, please check your resources!");
        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
    }

    public void testRegisterMLModel_CircuitBreakerNotOpenForAgent() {
        registerModelInput.setFunctionName(FunctionName.AGENT);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(thresholdCircuitBreaker);
        when(thresholdCircuitBreaker.getName()).thenReturn("Disk Circuit Breaker");
        when(thresholdCircuitBreaker.getThreshold()).thenReturn(87);
        expectedEx.expect(CircuitBreakingException.class);
        expectedEx.expectMessage("Disk Circuit Breaker is open, please check your resources!");
        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
    }

    public void testRegisterMLModel_InitModelIndexFailure() {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex_failure(mlIndicesHandler);

        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
        verify(modelHelper, never()).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
        verify(client, never()).index(any(), any());
    }

    public void testRegisterMLModel_IndexModelMetaFailure() {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index_failure(client);

        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client).index(any(), any());
        verify(modelHelper, never()).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Ignore
    public void testRegisterMLModel_IndexModelChunkFailure() throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index_ModelChunkFailure(client, modelId);
        setUpMock_DownloadModelFile(createTempChunkFiles(), 1000L);

        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client, times(2)).index(any(), any());
        verify(modelHelper).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
    }

    public void testRegisterMLModel_DownloadModelFileFailure() {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        setUpMock_DownloadModelFileFailure();

        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client).index(any(), any());
        verify(modelHelper).downloadAndSplit(eq(modelFormat), eq(modelId), eq(modelName), eq(version), eq(url), any(), any(), any());
    }

    public void testRegisterMLModel_RegisterPreBuildModel() throws PrivilegedActionException, IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        when(modelHelper.downloadPrebuiltModelMetaList(any(), any())).thenReturn(Collections.singletonList("demo"));
        when(modelHelper.isModelAllowed(any(), any())).thenReturn(true);
        MLRegisterModelInput pretrainedInput = mockPretrainedInput();
        doAnswer(invocation -> {
            ActionListener<MLRegisterModelInput> listener = (ActionListener<MLRegisterModelInput>) invocation.getArguments()[2];
            listener.onResponse(pretrainedInput);
            return null;
        }).when(modelHelper).downloadPrebuiltModelConfig(any(), any(), any());

        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexResponseActionListener = (ActionListener<IndexResponse>) invocation.getArguments()[1];
            indexResponseActionListener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());
        String[] newChunks = createTempChunkFiles();
        doAnswer(invocation -> {
            ActionListener<Map<String, Object>> listener = invocation.getArgument(7);
            Map<String, Object> result = new HashMap<>();
            result.put(MODEL_SIZE_IN_BYTES, modelContentSize);
            result.put(CHUNK_FILES, Arrays.asList(newChunks[0], newChunks[1]));
            result.put(MODEL_FILE_HASH, randomAlphaOfLength(10));
            listener.onResponse(result);
            return null;
        }).when(modelHelper).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
        MLTask pretrainedTask = MLTask
            .builder()
            .taskId("pretrained")
            .modelId("pretrained")
            .functionName(FunctionName.TEXT_EMBEDDING)
            .build();
        modelManager.registerMLModel(pretrainedInput, pretrainedTask);
        assertEquals(pretrainedTask.getFunctionName(), FunctionName.SPARSE_ENCODING);
        verify(mlTaskManager)
            .updateMLTask(
                eq("pretrained"),
                any(),
                eq(ImmutableMap.of(FUNCTION_NAME_FIELD, FunctionName.SPARSE_ENCODING)),
                eq((long) TIMEOUT_IN_MILLIS),
                eq(false)
            );
    }

    public void testRegisterMLRemoteModel() throws PrivilegedActionException, IOException {
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        when(modelHelper.downloadPrebuiltModelMetaList(any(), any())).thenReturn(Collections.singletonList("demo"));
        when(modelHelper.isModelAllowed(any(), any())).thenReturn(true);
        MLRegisterModelInput pretrainedInput = mockRemoteModelInput(true);
        MLTask pretrainedTask = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        GetResponse getResponse = prepareMLModelGroup();
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGrouplistener = invocation.getArgument(1);
            getModelGrouplistener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexResponseActionListener = invocation.getArgument(1);
            indexResponseActionListener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        when(indexResponse.getId()).thenReturn("mockIndexId");
        modelManager.registerMLRemoteModel(sdkClient, pretrainedInput, pretrainedTask, listener);
        assertEquals(pretrainedTask.getFunctionName(), FunctionName.REMOTE);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
    }

    @Test
    public void testRegisterMLRemoteModelModelGroupNotFoundException() throws PrivilegedActionException, IOException {
        // Create listener and capture the failure
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);

        // Setup mocks
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        when(modelHelper.downloadPrebuiltModelMetaList(any(), any())).thenReturn(Collections.singletonList("demo"));
        when(modelHelper.isModelAllowed(any(), any())).thenReturn(true);

        // Create test inputs
        MLRegisterModelInput pretrainedInput = mockRemoteModelInput(true);
        MLTask pretrainedTask = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();

        // Mock index handler
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        // Mock client.get() to throw IndexNotFoundException
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGroupListener = invocation.getArgument(1);
            getModelGroupListener.onFailure(new IndexNotFoundException("Test", "test"));
            return null;
        }).when(client).get(any(), any());

        // Execute method under test
        modelManager.registerMLRemoteModel(sdkClient, pretrainedInput, pretrainedTask, listener);

        // Verify the listener's onFailure was called with correct exception
        verify(listener).onFailure(exceptionCaptor.capture());
        Exception exception = exceptionCaptor.getValue();

        // Verify exception type and message
        assertTrue(exception instanceof OpenSearchStatusException);
        assertEquals("Model group not found", exception.getMessage());
        assertEquals(RestStatus.NOT_FOUND, ((OpenSearchStatusException) exception).status());
    }

    public void testRegisterMLRemoteModel_SkipMemoryCBOpen() throws IOException {
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB())
            .thenThrow(
                new CircuitBreakingException(
                    "Memory Circuit Breaker is open, please check your resources!",
                    CircuitBreaker.Durability.TRANSIENT
                )
            );
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        when(modelHelper.isModelAllowed(any(), any())).thenReturn(true);
        MLRegisterModelInput pretrainedInput = mockRemoteModelInput(true);
        MLTask pretrainedTask = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        GetResponse getResponse = prepareMLModelGroup();
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGrouplistener = invocation.getArgument(1);
            getModelGrouplistener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexResponseActionListener = (ActionListener<IndexResponse>) invocation.getArguments()[1];
            indexResponseActionListener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());
        when(indexResponse.getId()).thenReturn("mockIndexId");
        modelManager.registerMLRemoteModel(sdkClient, pretrainedInput, pretrainedTask, listener);
        assertEquals(pretrainedTask.getFunctionName(), FunctionName.REMOTE);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
    }

    public void testRegisterMLRemoteModel_EncryptFailure_FailsTaskAndListener() throws IOException {
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        Connector connector = mock(Connector.class);
        doAnswer(invocation -> {
            ActionListener<Boolean> encryptListener = invocation.getArgument(2);
            encryptListener.onFailure(new MLException("Master key not ready"));
            return null;
        }).when(connector).encrypt(any(), any(), any());
        MLRegisterModelInput input = mockRemoteModelInput(true).toBuilder().connector(connector).build();
        MLTask task = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mockModelGroupGet();

        modelManager.registerMLRemoteModel(sdkClient, input, task, listener);

        verify(listener).onFailure(exceptionCaptor.capture());
        assertEquals("Master key not ready", exceptionCaptor.getValue().getMessage());
        verify(mlTaskManager).updateMLTask(eq("pretrained"), any(), anyMap(), anyLong(), eq(true));
    }

    public void testRegisterMLRemoteModel_EncryptThrows_FailsTaskAndListener() throws IOException {
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        Connector connector = mock(Connector.class);
        doThrow(new IllegalStateException("encrypt failed")).when(connector).encrypt(any(), any(), any());
        MLRegisterModelInput input = mockRemoteModelInput(true).toBuilder().connector(connector).build();
        MLTask task = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mockModelGroupGet();

        modelManager.registerMLRemoteModel(sdkClient, input, task, listener);

        verify(listener).onFailure(exceptionCaptor.capture());
        assertEquals("encrypt failed", exceptionCaptor.getValue().getMessage());
        verify(mlTaskManager).updateMLTask(eq("pretrained"), any(), anyMap(), anyLong(), eq(true));
    }

    public void testRegisterMLRemoteModel_InitModelIndexFalse_FailsTaskAndListener() throws IOException {
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        MLRegisterModelInput input = mockRemoteModelInput(true);
        MLTask task = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, false);
        mockModelGroupGet();

        modelManager.registerMLRemoteModel(sdkClient, input, task, listener);

        verify(listener).onFailure(exceptionCaptor.capture());
        assertEquals("No response to create ML Model index", exceptionCaptor.getValue().getMessage());
        verify(mlTaskManager).updateMLTask(eq("pretrained"), any(), anyMap(), anyLong(), eq(true));
    }

    private void mockModelGroupGet() throws IOException {
        GetResponse getResponse = prepareMLModelGroup();
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGroupListener = invocation.getArgument(1);
            getModelGroupListener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());
    }

    public void testIndexRemoteModel() throws PrivilegedActionException, IOException {
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        when(modelHelper.downloadPrebuiltModelMetaList(any(), any())).thenReturn(Collections.singletonList("demo"));
        when(modelHelper.isModelAllowed(any(), any())).thenReturn(true);
        MLRegisterModelInput pretrainedInput = mockRemoteModelInput(true);
        MLTask pretrainedTask = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        GetResponse getResponse = prepareMLModelGroup();

        IndexResponse indexResponse = new IndexResponse(new ShardId("test", "test", 1), "mockIndexId", 1l, 1l, 1l, true);
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGrouplistener = invocation.getArgument(1);
            getModelGrouplistener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexResponseActionListener = (ActionListener<IndexResponse>) invocation.getArguments()[1];
            indexResponseActionListener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());
        modelManager.indexRemoteModel(pretrainedInput, pretrainedTask, "1.0.0");
        assertEquals(pretrainedTask.getFunctionName(), FunctionName.REMOTE);
        verify(mlTaskManager).updateMLTask(anyString(), any(), anyMap(), anyLong(), anyBoolean());
        verify(modelManager).deployModelAfterRegistering(any(), anyString());

    }

    @Test
    public void testRegisterModelMeta_UsesCustomModelId() throws IOException {
        MLRegisterModelMetaInput metaInput = new MLRegisterModelMetaInput(
            "test-model",
            FunctionName.TEXT_EMBEDDING,
            "model_group_id",
            "1.0",
            "description",
            null,
            null,
            MLModelFormat.TORCH_SCRIPT,
            MLModelState.REGISTERING,
            200L,
            "hash",
            TextEmbeddingModelConfig
                .builder()
                .modelType("bert")
                .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
                .embeddingDimension(384)
                .build(),
            null,
            2,
            null,
            null,
            null,
            null,
            null,
            null,
            "custom-model-id"
        );
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        ArgumentCaptor<IndexRequest> indexRequestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexListener = invocation.getArgument(1);
            indexListener.onResponse(new IndexResponse(new ShardId("test", "test", 1), "custom-model-id", 1L, 1L, 1L, true));
            return null;
        }).when(client).index(indexRequestCaptor.capture(), any());

        modelManager.registerModelMeta(metaInput, actionListener);

        verify(actionListener).onResponse("custom-model-id");
        IndexRequest indexRequest = indexRequestCaptor.getValue();
        assertEquals("custom-model-id", indexRequest.id());
        assertEquals(DocWriteRequest.OpType.CREATE, indexRequest.opType());
    }

    @Test
    public void testRegisterModelMeta_DuplicateCustomModelId() throws IOException {
        MLRegisterModelMetaInput metaInput = new MLRegisterModelMetaInput(
            "test-model",
            FunctionName.TEXT_EMBEDDING,
            "model_group_id",
            "1.0",
            "description",
            null,
            null,
            MLModelFormat.TORCH_SCRIPT,
            MLModelState.REGISTERING,
            200L,
            "hash",
            TextEmbeddingModelConfig
                .builder()
                .modelType("bert")
                .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
                .embeddingDimension(384)
                .build(),
            null,
            2,
            null,
            null,
            null,
            null,
            null,
            null,
            "custom-model-id"
        );
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        VersionConflictEngineException conflict = new VersionConflictEngineException(
            new ShardId("test", "test", 1),
            "custom-model-id",
            "document already exists"
        );
        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexListener = invocation.getArgument(1);
            indexListener.onFailure(conflict);
            return null;
        }).when(client).index(any(), any());

        modelManager.registerModelMeta(metaInput, actionListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof OpenSearchStatusException);
        assertEquals("model id 'custom-model-id' already exists", exceptionCaptor.getValue().getMessage());
        assertEquals(RestStatus.CONFLICT, ((OpenSearchStatusException) exceptionCaptor.getValue()).status());
    }

    @Test
    public void testRegisterModelMeta_HiddenModelUsesModelNameWithoutCreateOpType() throws IOException {
        MLRegisterModelMetaInput metaInput = new MLRegisterModelMetaInput(
            modelName,
            FunctionName.TEXT_EMBEDDING,
            "model_group_id",
            "1.0",
            "description",
            null,
            null,
            MLModelFormat.TORCH_SCRIPT,
            MLModelState.REGISTERING,
            200L,
            "hash",
            TextEmbeddingModelConfig
                .builder()
                .modelType("bert")
                .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
                .embeddingDimension(384)
                .build(),
            null,
            2,
            null,
            null,
            null,
            null,
            true,
            null,
            null
        );
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        ArgumentCaptor<IndexRequest> indexRequestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexListener = invocation.getArgument(1);
            indexListener.onResponse(new IndexResponse(new ShardId("test", "test", 1), modelName, 1L, 1L, 1L, true));
            return null;
        }).when(client).index(indexRequestCaptor.capture(), any());

        modelManager.registerModelMeta(metaInput, actionListener);

        IndexRequest indexRequest = indexRequestCaptor.getValue();
        assertEquals(modelName, indexRequest.id());
        assertEquals(DocWriteRequest.OpType.INDEX, indexRequest.opType());
    }

    @Test
    public void testRegisterModelMeta_rejectsCustomModelIdForHiddenModel() throws IOException {
        MLRegisterModelMetaInput metaInput = new MLRegisterModelMetaInput(
            modelName,
            FunctionName.TEXT_EMBEDDING,
            "model_group_id",
            "1.0",
            "description",
            null,
            null,
            MLModelFormat.TORCH_SCRIPT,
            MLModelState.REGISTERING,
            200L,
            "hash",
            TextEmbeddingModelConfig
                .builder()
                .modelType("bert")
                .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
                .embeddingDimension(384)
                .build(),
            null,
            2,
            null,
            null,
            null,
            null,
            true,
            null,
            "different-id"
        );
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        modelManager.registerModelMeta(metaInput, actionListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof IllegalArgumentException);
        assertEquals("Cannot specify custom model id for hidden models", exceptionCaptor.getValue().getMessage());
    }

    @Test
    public void testRegisterModelMeta_rejectsCustomModelIdForMetricsCorrelationModel() throws IOException {
        MLRegisterModelMetaInput metaInput = new MLRegisterModelMetaInput(
            modelName,
            FunctionName.METRICS_CORRELATION,
            "model_group_id",
            "1.0",
            "description",
            null,
            null,
            MLModelFormat.TORCH_SCRIPT,
            MLModelState.REGISTERING,
            200L,
            "hash",
            MetricsCorrelationModelConfig.builder().modelType("testModelType").build(),
            null,
            2,
            null,
            null,
            null,
            null,
            false,
            null,
            "different-id"
        );
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        modelManager.registerModelMeta(metaInput, actionListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof IllegalArgumentException);
        assertEquals("Cannot specify custom model id for metrics correlation models", exceptionCaptor.getValue().getMessage());
    }

    @Test
    public void testIndexRemoteModel_UsesCustomModelId() throws Exception {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        MLRegisterModelInput inputWithCustomId = mockRemoteModelInput(false).toBuilder().modelId("custom-remote-model").build();
        MLTask remoteTask = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        GetResponse getResponse = prepareMLModelGroup();
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGrouplistener = invocation.getArgument(1);
            getModelGrouplistener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        SdkClient mockSdkClient = mock(SdkClient.class);
        PutDataObjectResponse putResponse = mock(PutDataObjectResponse.class);
        IndexResponse customIndexResponse = new IndexResponse(new ShardId("test", "test", 1), "custom-remote-model", 1L, 1L, 1L, true);
        when(putResponse.indexResponse()).thenReturn(customIndexResponse);

        ArgumentCaptor<PutDataObjectRequest> putRequestCaptor = ArgumentCaptor.forClass(PutDataObjectRequest.class);
        when(mockSdkClient.putDataObjectAsync(putRequestCaptor.capture())).thenReturn(CompletableFuture.completedFuture(putResponse));

        java.lang.reflect.Field sdkClientField = MLModelManager.class.getDeclaredField("sdkClient");
        sdkClientField.setAccessible(true);
        SdkClient originalSdkClient = (SdkClient) sdkClientField.get(modelManager);
        sdkClientField.set(modelManager, mockSdkClient);
        try {
            modelManager.indexRemoteModel(inputWithCustomId, remoteTask, "1.0.0");
        } finally {
            sdkClientField.set(modelManager, originalSdkClient);
        }

        assertEquals("custom-remote-model", putRequestCaptor.getValue().id());
        assertEquals("custom-remote-model", remoteTask.getModelId());
    }

    @Test
    public void testRegisterMLRemoteModel_DuplicateCustomModelId() throws Exception {
        ActionListener<MLRegisterModelResponse> listener = mock(ActionListener.class);
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        MLRegisterModelInput inputWithCustomId = mockRemoteModelInput(false).toBuilder().modelId("custom-remote-model").build();
        MLTask remoteTask = MLTask.builder().taskId("pretrained").modelId("pretrained").functionName(FunctionName.REMOTE).build();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);

        GetResponse getResponse = prepareMLModelGroup();
        doAnswer(invocation -> {
            ActionListener<GetResponse> getModelGrouplistener = invocation.getArgument(1);
            getModelGrouplistener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        mock_client_update(client);

        VersionConflictEngineException conflict = new VersionConflictEngineException(
            new ShardId("test", "test", 1),
            "custom-remote-model",
            "document already exists"
        );
        doAnswer(invocation -> {
            ActionListener<IndexResponse> indexListener = invocation.getArgument(1);
            indexListener.onFailure(conflict);
            return null;
        }).when(client).index(any(), any());

        modelManager.registerMLRemoteModel(sdkClient, inputWithCustomId, remoteTask, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof OpenSearchStatusException);
        assertEquals("model id 'custom-remote-model' already exists", exceptionCaptor.getValue().getMessage());
        assertEquals(RestStatus.CONFLICT, ((OpenSearchStatusException) exceptionCaptor.getValue()).status());
    }

    @Ignore
    public void testRegisterMLModel_DownloadModelFile() throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        String[] newChunks = createTempChunkFiles();
        setUpMock_DownloadModelFile(newChunks, 1000L);

        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client, times(3)).index(any(), any());
        verify(modelHelper).downloadAndSplit(eq(modelFormat), eq(modelId), eq(modelName), eq(version), eq(url), any(), any(), any());
    }

    public void testRegisterMLModel_CustomModelId_ChunkWritesAreCreateOnly() throws IOException {
        List<IndexRequest> requests = registerFromUrlAndCaptureIndexRequests(registerModelInput.toBuilder().modelId(modelId).build());
        assertEquals(modelId + "_0", requests.get(1).id());
        assertEquals(DocWriteRequest.OpType.CREATE, requests.get(1).opType());
        assertEquals(modelId + "_1", requests.get(2).id());
        assertEquals(DocWriteRequest.OpType.CREATE, requests.get(2).opType());
    }

    public void testRegisterMLModel_GeneratedModelId_ChunkWritesStayPlainIndex() throws IOException {
        List<IndexRequest> requests = registerFromUrlAndCaptureIndexRequests(registerModelInput);
        assertEquals(DocWriteRequest.OpType.INDEX, requests.get(1).opType());
        assertEquals(DocWriteRequest.OpType.INDEX, requests.get(2).opType());
    }

    public void testRegisterMLModel_HiddenModel_ChunkWritesStayPlainIndex() throws IOException {
        // a hidden model is re-registered over its own fixed id, so its chunks must keep overwriting
        List<IndexRequest> requests = registerFromUrlAndCaptureIndexRequests(
            registerModelInput.toBuilder().modelId(modelName).isHidden(true).build()
        );
        assertEquals(DocWriteRequest.OpType.INDEX, requests.get(1).opType());
        assertEquals(DocWriteRequest.OpType.INDEX, requests.get(2).opType());
    }

    public void testRegisterMLModel_CustomModelId_ChunkIdCollisionFailsWithoutOverwriting() throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        String chunkId = modelId + "_0";
        // the model document is created, then chunk 0 lands on an id another document already holds
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            IndexResponse indexResponse = mock(IndexResponse.class);
            when(indexResponse.getId()).thenReturn(modelId);
            listener.onResponse(indexResponse);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new VersionConflictEngineException(new ShardId("test", "test", 1), chunkId, "document already exists"));
            return null;
        }).when(client).index(any(), any());
        mockDownloadAndSplitIntoTwoChunks();

        modelManager.registerMLModel(registerModelInput.toBuilder().modelId(modelId).build(), mlTask);

        // stops at the conflicting chunk, fails the task and removes the half-registered model
        verify(client, times(2)).index(any(), any());
        ArgumentCaptor<Map<String, Object>> taskUpdate = ArgumentCaptor.forClass(Map.class);
        verify(mlTaskManager, atLeastOnce()).updateMLTask(eq("taskId1"), any(), taskUpdate.capture(), anyLong(), eq(true));
        assertEquals(MLTaskState.FAILED, taskUpdate.getValue().get(MLTask.STATE_FIELD));
        ArgumentCaptor<DeleteRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteRequest.class);
        verify(client, atLeastOnce()).delete(deleteCaptor.capture());
        assertEquals(modelId, deleteCaptor.getValue().id());
    }

    private List<IndexRequest> registerFromUrlAndCaptureIndexRequests(MLRegisterModelInput input) throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        mockDownloadAndSplitIntoTwoChunks();

        modelManager.registerMLModel(input, mlTask);

        ArgumentCaptor<IndexRequest> captor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client, times(3)).index(captor.capture(), any());
        return captor.getAllValues();
    }

    // setUpMock_DownloadModelFile answers on argument 6, which is the function name since downloadAndSplit grew an argument
    private void mockDownloadAndSplitIntoTwoChunks() throws IOException {
        String[] chunks = createTempChunkFiles();
        doAnswer(invocation -> {
            ActionListener<Map<String, Object>> listener = invocation.getArgument(7);
            listener
                .onResponse(Map.of(MODEL_SIZE_IN_BYTES, 1000L, CHUNK_FILES, Arrays.asList(chunks[0], chunks[1]), MODEL_FILE_HASH, "hash"));
            return null;
        }).when(modelHelper).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Ignore
    public void testRegisterMLModel_DeployModel() throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        String[] newChunks = createTempChunkFiles();
        setUpMock_DownloadModelFile(newChunks, 1000L);
        mock_client_update(client);

        MLRegisterModelInput mlRegisterModelInput = registerModelInput.toBuilder().deployModel(true).build();
        modelManager.registerMLModel(mlRegisterModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client, times(3)).index(any(), any());
        verify(modelHelper).downloadAndSplit(eq(modelFormat), eq(modelId), eq(modelName), eq(version), eq(url), any(), any(), any());
        verify(client).execute(eq(MLDeployModelAction.INSTANCE), any(), any());
    }

    @Ignore
    public void testRegisterMLModel_DeployModel_failure() throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        String[] newChunks = createTempChunkFiles();
        setUpMock_DownloadModelFile(newChunks, 1000L);
        mock_client_update_failure(client);

        MLRegisterModelInput mlRegisterModelInput = registerModelInput.toBuilder().deployModel(true).build();
        modelManager.registerMLModel(mlRegisterModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client, times(3)).index(any(), any());
        verify(modelHelper).downloadAndSplit(eq(modelFormat), eq(modelId), eq(modelName), eq(version), eq(url), any(), any(), any());
        verify(client, never()).execute(eq(MLDeployModelAction.INSTANCE), any(), any());
    }

    public void testRegisterMLModel_DownloadModelFile_ModelFileSizeExceedLimit() throws IOException {
        doNothing().when(mlTaskManager).checkLimitAndAddRunningTask(any(), any());
        when(mlCircuitBreakerService.checkOpenCB()).thenReturn(null);
        when(threadPool.executor(REGISTER_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        String[] newChunks = createTempChunkFiles();
        setUpMock_DownloadModelFile(newChunks, 10 * 1024 * 1024 * 1024L);

        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlIndicesHandler).initModelIndexIfAbsent(any());
        verify(client, times(1)).index(any(), any());
        verify(modelHelper).downloadAndSplit(eq(modelFormat), eq(modelId), eq(modelName), eq(version), eq(url), any(), any(), any());
    }

    public void testRegisterModel_ClientFailedToGetThreadPool() {
        mock_client_ThreadContext_Exception(client, threadPool, threadContext);
        modelManager.registerMLModel(registerModelInput, mlTask);
        verify(mlIndicesHandler, never()).initModelIndexIfAbsent(any());
    }

    public void testDeployModel_FailedToGetModel() {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        String[] nodes = new String[] { "node1", "node2" };
        mlTask.setWorkerNodes(List.of(nodes));
        ActionListener<String> listener = mock(ActionListener.class);
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_threadpool(threadPool, taskExecutorService);
        mock_client_get_failure(client);

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener1 = invocation.getArgument(1);
            listener1.onFailure(new RuntimeException("get doc failure"));
            return null;
        }).when(client).get(any(), any());

        mock_client_ThreadContext(client, threadPool, threadContext);
        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);
        assertFalse(modelManager.isModelRunningOnNode(modelId));
        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertEquals("Failed to get data object from index .plugins-ml-model", exception.getValue().getMessage());
        verify(mlStats)
            .createCounterStatIfAbsent(
                eq(FunctionName.TEXT_EMBEDDING),
                eq(ActionName.DEPLOY),
                eq(MLActionLevelStat.ML_ACTION_FAILURE_COUNT)
            );
    }

    public void testDeployModel_GetModelResponse_NotExist() {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        String[] nodes = new String[] { "node1", "node2" };
        mlTask.setWorkerNodes(List.of(nodes));
        ActionListener<String> listener = mock(ActionListener.class);
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_threadpool(threadPool, taskExecutorService);
        mock_client_get_NotExist(client);
        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);
        assertFalse(modelManager.isModelRunningOnNode(modelId));
        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertEquals("Failed to find model", exception.getValue().getMessage());
        verify(mlStats)
            .createCounterStatIfAbsent(
                eq(FunctionName.TEXT_EMBEDDING),
                eq(ActionName.DEPLOY),
                eq(MLActionLevelStat.ML_ACTION_FAILURE_COUNT)
            );
    }

    public void testDeployModel_GetModelResponse_wrong_hash_value() {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        modelChunk0 = model.toBuilder().content(Base64.getEncoder().encodeToString("test chunk1".getBytes(StandardCharsets.UTF_8))).build();
        String[] nodes = new String[] { "node1", "node2" };
        mlTask.setWorkerNodes(List.of(nodes));
        ActionListener<String> listener = mock(ActionListener.class);
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        setUpMock_GetModel(model);
        setUpMock_GetModel(modelChunk0);
        setUpMock_GetModel(modelChunk0);
        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);
        assertFalse(modelManager.isModelRunningOnNode(modelId));
        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertEquals("model content changed", exception.getValue().getMessage());
        verify(mlStats)
            .createCounterStatIfAbsent(
                eq(FunctionName.TEXT_EMBEDDING),
                eq(ActionName.DEPLOY),
                eq(MLActionLevelStat.ML_ACTION_REQUEST_COUNT)
            );
        verify(mlStats, never())
            .createCounterStatIfAbsent(
                eq(FunctionName.TEXT_EMBEDDING),
                eq(ActionName.DEPLOY),
                eq(MLActionLevelStat.ML_ACTION_FAILURE_COUNT)
            );
    }

    public void testDeployModel_GetModelResponse_FailedToDeploy() {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        String[] nodes = new String[] { "node1", "node2" };
        mlTask.setWorkerNodes(List.of(nodes));
        ActionListener<String> listener = mock(ActionListener.class);
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        setUpMock_GetModelChunks(model);
        // setUpMock_GetModel(modelChunk0);
        // setUpMock_GetModel(modelChunk1);
        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);
        assertFalse(modelManager.isModelRunningOnNode(modelId));
        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertEquals("Failed to deploy model " + modelId, exception.getValue().getMessage());
        verify(mlStats)
            .createCounterStatIfAbsent(
                eq(FunctionName.TEXT_EMBEDDING),
                eq(ActionName.DEPLOY),
                eq(MLActionLevelStat.ML_ACTION_FAILURE_COUNT)
            );
    }

    /**
     * A local-model deploy that finishes after the model was undeployed and redeployed on this node is stale. It frees
     * only its own instance: the model's files on this node are shared with the redeploy, which may still be loading
     * from them. The stale instance is a real DLModel, so its cleanup runs against real directories.
     */
    public void testDeployModel_LocalModel_StaleAttempt_keepsReplacementDeployFiles() throws IOException {
        List<Path> replacementFiles = setUpLocalModelDeploy(FunctionName.TEXT_EMBEDDING);
        when(modelCacheHelper.publishDeployedPredictor(eq(modelId), any(), any()))
            .thenThrow(new MLModelCacheHelper.StaleDeployAttemptException("model was redeployed"));
        ActionListener<String> listener = mock(ActionListener.class);

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);

        verify(listener).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        assertFilesExist(replacementFiles);
    }

    /** As above, when another attempt of the same model already published its predictor on this node. */
    public void testDeployModel_LocalModel_DeployedByAnotherAttempt_keepsItsFiles() throws IOException {
        List<Path> servingDeployFiles = setUpLocalModelDeploy(FunctionName.TEXT_EMBEDDING);
        when(modelCacheHelper.publishDeployedPredictor(eq(modelId), any(), any())).thenReturn(false);
        ActionListener<String> listener = mock(ActionListener.class);

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);

        verify(listener).onResponse("successful");
        assertFilesExist(servingDeployFiles);
    }

    /** The executor counterpart: a stale executor deploy releases its executor and does not close it. */
    public void testDeployModel_LocalExecutor_StaleAttempt_releasesItsExecutor() throws IOException {
        MLExecutable executable = setUpLocalExecutorDeploy();
        when(modelCacheHelper.publishDeployedExecutor(eq(modelId), any(), any()))
            .thenThrow(new MLModelCacheHelper.StaleDeployAttemptException("model was redeployed"));
        ActionListener<String> listener = mock(ActionListener.class);

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.METRICS_CORRELATION, true, false, mlTask, listener);

        verify(listener).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(executable).release();
        verify(executable, never()).close();
    }

    /** As above, when another attempt already published its executor on this node. */
    public void testDeployModel_LocalExecutor_DeployedByAnotherAttempt_releasesItsExecutor() throws IOException {
        MLExecutable executable = setUpLocalExecutorDeploy();
        when(modelCacheHelper.publishDeployedExecutor(eq(modelId), any(), any())).thenReturn(false);
        ActionListener<String> listener = mock(ActionListener.class);

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.METRICS_CORRELATION, true, false, mlTask, listener);

        verify(listener).onResponse("successful");
        verify(executable).release();
        verify(executable, never()).close();
    }

    private MLExecutable setUpLocalExecutorDeploy() throws IOException {
        setUpLocalModelDeploy(FunctionName.METRICS_CORRELATION);
        MLExecutable executable = mock(MLExecutable.class);
        doReturn(executable).when(mlEngine).deployExecute(any(MLModel.class), any());
        return executable;
    }

    /**
     * Sets up a local deploy on this node whose engine deploy returns a real DLModel, and writes files of another
     * deploy attempt of the same model into each directory a DLModel's {@code close()} deletes. Returns those files.
     */
    private List<Path> setUpLocalModelDeploy(FunctionName algorithm) throws IOException {
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(algorithm)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(
                TextEmbeddingModelConfig
                    .builder()
                    .modelType("bert")
                    .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
                    .embeddingDimension(384)
                    .build()
            )
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        mlTask.setWorkerNodes(List.of("node1", "node2"));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        setUpMock_GetModelChunks(model);

        // A real DLModel: its close() deletes the model's files through a real ModelHelper. Its fields are set by
        // reflection because this module does not compile against DJL, which subclassing it would need.
        DLModel deployed = new TextEmbeddingDenseModel();
        setDLModelField(deployed, "modelHelper", new ModelHelper(mlEngine));
        setDLModelField(deployed, "modelId", modelId);
        doReturn(deployed).when(mlEngine).deploy(any(MLModel.class), any());

        List<Path> files = List
            .of(
                mlEngine.getModelCachePath(modelId, modelName, version).resolve("model.pt"),
                mlEngine.getDeployModelPath(modelId).resolve("other-attempt").resolve("model.zip"),
                mlEngine.getRegisterModelPath(modelId, modelName, version).resolve("tokenizer.json")
            );
        for (Path file : files) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "another deploy attempt");
        }
        return files;
    }

    private static void setDLModelField(DLModel model, String name, Object value) {
        try {
            java.lang.reflect.Field field = DLModel.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(model, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void assertFilesExist(List<Path> files) {
        for (Path file : files) {
            assertTrue(file + " was deleted", Files.exists(file));
        }
    }

    /**
     * The model document is shared by every node and is rewritten concurrently: while new nodes join, the sync up job or
     * another deploy task can set it to PARTIALLY_DEPLOYED right after a redeploy set it to DEPLOYING. A node's own deploy
     * must not fail because of that.
     */
    public void testDeployModel_modelDocNoLongerDeploying_notRejectedByStateCheck() {
        for (MLModelState docState : List.of(MLModelState.PARTIALLY_DEPLOYED, MLModelState.DEPLOYED)) {
            org.mockito.Mockito.clearInvocations(modelCacheHelper);
            MLModelConfig modelConfig = TextEmbeddingModelConfig
                .builder()
                .modelType("bert")
                .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
                .embeddingDimension(384)
                .build();
            model = MLModel
                .builder()
                .modelId(modelId)
                .modelState(docState)
                .algorithm(FunctionName.TEXT_EMBEDDING)
                .name(modelName)
                .version(version)
                .totalChunks(2)
                .modelFormat(MLModelFormat.TORCH_SCRIPT)
                .modelConfig(modelConfig)
                .modelContentHash(modelContentHashValue)
                .modelContentSizeInBytes(modelContentSize)
                .build();
            mlTask.setWorkerNodes(List.of("node1", "node2"));
            ActionListener<String> listener = mock(ActionListener.class);
            when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
            when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
            when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
            mock_client_ThreadContext(client, threadPool, threadContext);
            mock_threadpool(threadPool, taskExecutorService);
            setUpMock_GetModelChunks(model);

            modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);

            ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
            verify(listener).onFailure(exception.capture());
            // the mocked chunks cannot be loaded, so the deploy still fails later, but never on the shared doc's state
            for (Throwable t = exception.getValue(); t != null; t = t.getCause()) {
                assertFalse(
                    docState + ": " + t.getMessage(),
                    String.valueOf(t.getMessage()).contains("should only be called when model is in DEPLOYING state")
                );
            }
            assertEquals("Failed to deploy model " + modelId, exception.getValue().getMessage());
        }
    }

    /**
     * Registration and update now refuse to attach an MCP connector to a model, but documents written before those
     * checks existed are still out there. Deploying one used to succeed and then fail as an unclassified 500 on the
     * first predict; the deploy itself should report it.
     */
    public void testDeployModel_McpBackedRemoteModelRejected() {
        MLModel mcpBackedModel = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connector(
                McpConnector
                    .builder()
                    .name("mcp")
                    .protocol(ConnectorProtocols.MCP_SSE)
                    .url("https://api.openai.com/mcp")
                    .credential(Map.of("key", "value"))
                    .build()
            )
            .build();
        ActionListener<String> listener = mock(ActionListener.class);
        mlTask.setWorkerNodes(List.of("node1", "node2"));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(2);
            actionListener.onResponse(mcpBackedModel);
            return null;
        }).when(modelManager).getModel(any(), any(), any());

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.REMOTE, true, false, mlTask, listener);

        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertTrue(exception.getValue().getMessage().contains("is backed by an MCP connector"));
        assertEquals(RestStatus.BAD_REQUEST, ExceptionsHelper.status(exception.getValue()));
        // Without this the model stays DEPLOYING in the node cache and the next deploy is refused as a duplicate.
        verify(modelCacheHelper).removeModelIfOwner(eq(modelId), notNull(), same(exception.getValue()));
    }

    /** Same rejection when the connector is fetched by id rather than carried inline on the model. */
    public void testDeployModel_McpBackedRemoteModelRejected_connectorFetchedById() {
        MLModel mcpBackedModel = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connectorId("mcpConnectorId")
            .build();
        ActionListener<String> listener = mock(ActionListener.class);
        mlTask.setWorkerNodes(List.of("node1", "node2"));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(2);
            actionListener.onResponse(mcpBackedModel);
            return null;
        }).when(modelManager).getModel(any(), any(), any());
        doAnswer(invocation -> {
            ActionListener<Connector> connectorListener = invocation.getArgument(2);
            connectorListener
                .onResponse(
                    McpConnector
                        .builder()
                        .name("mcp")
                        .protocol(ConnectorProtocols.MCP_STREAMABLE_HTTP)
                        .url("https://api.openai.com/mcp")
                        .credential(Map.of("key", "value"))
                        .build()
                );
            return null;
        }).when(modelManager).getConnector(eq("mcpConnectorId"), any(), any());

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.REMOTE, true, false, mlTask, listener);

        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertTrue(exception.getValue().getMessage().contains("is backed by an MCP connector"));
        verify(modelCacheHelper).removeModelIfOwner(eq(modelId), notNull(), same(exception.getValue()));
    }

    /**
     * A remote model whose predictor fails to initialise (for example because the master key used to decrypt the
     * connector credential is not ready yet on a freshly started node) must not leave its DEPLOYING entry in the node
     * cache. Otherwise isModelRunningOnNode stays true and every later deploy on this node fails with "Duplicate deploy
     * model task", leaving the model stuck PARTIALLY_DEPLOYED.
     */
    public void testDeployModel_RemoteModelInitFailed_removesModelFromCache() {
        MLModel remoteModel = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connector(HttpConnector.builder().name("http").protocol(ConnectorProtocols.HTTP).credential(Map.of("key", "value")).build())
            .build();
        ActionListener<String> listener = mock(ActionListener.class);
        mlTask.setWorkerNodes(List.of("node1", "node2"));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(2);
            actionListener.onResponse(remoteModel);
            return null;
        }).when(modelManager).getModel(any(), any(), any());
        doAnswer(invocation -> {
            ActionListener<Predictable> predictableListener = invocation.getArgument(2);
            predictableListener.onFailure(new RuntimeException("Fetching master key timed out."));
            return null;
        }).when(mlEngine).deploy(any(MLModel.class), anyMap(), any(ActionListener.class));

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.REMOTE, true, false, mlTask, listener);

        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertEquals("Fetching master key timed out.", exception.getValue().getMessage());
        verify(modelCacheHelper).removeModelIfOwner(eq(modelId), notNull(), same(exception.getValue()));
        verify(modelCacheHelper, never()).setModelState(modelId, MLModelState.DEPLOYED);
        verify(mlStats)
            .createCounterStatIfAbsent(eq(FunctionName.REMOTE), eq(ActionName.DEPLOY), eq(MLActionLevelStat.ML_ACTION_FAILURE_COUNT));
    }

    /** Same cleanup when the connector cannot be fetched by id. */
    public void testDeployModel_RemoteModelGetConnectorFailed_removesModelFromCache() {
        MLModel remoteModel = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connectorId("connectorId")
            .build();
        ActionListener<String> listener = mock(ActionListener.class);
        mlTask.setWorkerNodes(List.of("node1", "node2"));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(2);
            actionListener.onResponse(remoteModel);
            return null;
        }).when(modelManager).getModel(any(), any(), any());
        doAnswer(invocation -> {
            ActionListener<Connector> connectorListener = invocation.getArgument(2);
            connectorListener.onFailure(new RuntimeException("Failed to get connector"));
            return null;
        }).when(modelManager).getConnector(eq("connectorId"), any(), any());

        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.REMOTE, true, false, mlTask, listener);

        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exception.capture());
        assertEquals("Failed to get connector", exception.getValue().getMessage());
        verify(modelCacheHelper).removeModelIfOwner(eq(modelId), notNull(), same(exception.getValue()));
        verify(mlEngine, never()).deploy(any(MLModel.class), anyMap(), any(ActionListener.class));
    }

    /**
     * Concurrent automatic deploys of one model on a node run as a single attempt: the first request deploys and the
     * others wait for its result, so there is no second attempt whose late failure could evict the first one's work.
     */
    public void testAutoDeploy_ConcurrentRequestsShareOneAttempt() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> first = mock(ActionListener.class);
        ActionListener<String> second = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), first);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), second);
        assertEquals(1, engineDeploys.size());

        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(predictor);

        verify(first).onResponse("successful");
        verify(second).onResponse("successful");
        // The joined caller is notified on the remote predict pool, not inline on the leader's thread.
        verify(threadPool).executor(REMOTE_PREDICT_THREAD_POOL);
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(predictor, cacheHelper.getPredictor(modelId));
        verify(predictor, never()).close();
        verify(predictor, never()).release();
    }

    /**
     * A caller that joined an automatic deploy runs its predict through the remote predict pool's bounded queue: when
     * the queue is full it is rejected, instead of being forced onto the queue past its capacity.
     */
    public void testAutoDeploy_SuccessWithFullPredictPool_rejectsJoinedCaller() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<Boolean> submitted = new ArrayList<>();
        ExecutorService pool = fullPool(submitted);
        when(threadPool.executor(REMOTE_PREDICT_THREAD_POOL)).thenReturn(pool);
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> leader = mock(ActionListener.class);
        ActionListener<String> joined = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), leader);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), joined);
        engineDeploys.get(0).onResponse(mock(Predictable.class));

        verify(leader).onResponse("successful");
        verify(joined).onFailure(any(OpenSearchRejectedExecutionException.class));
        verify(joined, never()).onResponse(any());
        assertEquals(List.of(false), submitted);
    }

    /** A failed automatic deploy still reaches the callers that joined it when the remote predict pool is full. */
    public void testAutoDeploy_FailureWithFullPredictPool_stillNotifiesJoinedCaller() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<Boolean> submitted = new ArrayList<>();
        ExecutorService pool = fullPool(submitted);
        when(threadPool.executor(REMOTE_PREDICT_THREAD_POOL)).thenReturn(pool);
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> leader = mock(ActionListener.class);
        ActionListener<String> joined = mock(ActionListener.class);
        RuntimeException deployFailure = new RuntimeException("deploy failed");

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), leader);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), joined);
        engineDeploys.get(0).onFailure(deployFailure);

        verify(leader).onFailure(deployFailure);
        verify(joined).onFailure(deployFailure);
        assertTrue(submitted.isEmpty());
    }

    /**
     * When the deploy pool is full, an automatic deploy's getModel failure still ends the attempt: its callers fail
     * and a later caller starts a fresh deploy instead of waiting on the dead one.
     */
    public void testAutoDeploy_GetModelFailureWithFullDeployPool_endsTheAttempt() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<Boolean> submitted = new ArrayList<>();
        ExecutorService pool = fullPool(submitted);
        when(threadPool.executor(DEPLOY_THREAD_POOL)).thenReturn(pool);
        List<ActionListener<MLModel>> getModels = captureGetModels(manager);
        ActionListener<String> leader = mock(ActionListener.class);
        ActionListener<String> joined = mock(ActionListener.class);
        RuntimeException getModelFailure = new RuntimeException("get model failed");

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), leader);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), joined);
        getModels.get(0).onFailure(getModelFailure);

        verify(leader).onFailure(getModelFailure);
        verify(joined).onFailure(getModelFailure);
        assertTrue(submitted.isEmpty());
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), mock(ActionListener.class));
        assertEquals(2, getModels.size());
    }

    /**
     * When the deploy pool is full, an automatic deploy's fetched model is not forced onto it: the deploy work is
     * rejected, the attempt fails for all its callers, and a later caller starts a fresh deploy.
     */
    public void testAutoDeploy_GetModelSuccessWithFullDeployPool_failsTheAttempt() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<Boolean> submitted = new ArrayList<>();
        ExecutorService pool = fullPool(submitted);
        when(threadPool.executor(DEPLOY_THREAD_POOL)).thenReturn(pool);
        List<ActionListener<MLModel>> getModels = captureGetModels(manager);
        ActionListener<String> leader = mock(ActionListener.class);
        ActionListener<String> joined = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), leader);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), joined);
        getModels.get(0).onResponse(remoteModelWithConnector());

        verify(leader).onFailure(any(OpenSearchRejectedExecutionException.class));
        verify(joined).onFailure(any(OpenSearchRejectedExecutionException.class));
        assertEquals(List.of(false), submitted);
        assertFalse(cacheHelper.isModelRunningOnNode(modelId));
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), mock(ActionListener.class));
        assertEquals(2, getModels.size());
    }

    /**
     * An executor whose queue is full: like OpenSearch's thread pools it rejects every submitted task through the
     * task's own onRejection, and records whether each task asked to be forced past the queue limit.
     */
    private static ExecutorService fullPool(List<Boolean> submitted) {
        ExecutorService pool = mock(ExecutorService.class);
        doAnswer(invocation -> {
            AbstractRunnable task = invocation.getArgument(0);
            submitted.add(task.isForceExecution());
            task.onRejection(new OpenSearchRejectedExecutionException("queue full"));
            return null;
        }).when(pool).execute(any());
        return pool;
    }

    private static List<ActionListener<MLModel>> captureGetModels(MLModelManager manager) {
        List<ActionListener<MLModel>> getModels = new ArrayList<>();
        doAnswer(invocation -> {
            getModels.add(invocation.getArgument(2));
            return null;
        }).when(manager).getModel(any(), any(), any());
        return getModels;
    }

    /** A synchronous failure ends the automatic deploy attempt, so the next one starts a fresh deploy. */
    public void testAutoDeploy_SynchronousFailure_endsTheAttempt() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> failed = mock(ActionListener.class);
        ActionListener<String> next = mock(ActionListener.class);

        MLTask brokenTask = mock(MLTask.class);
        when(brokenTask.getWorkerNodes()).thenThrow(new IllegalStateException("synchronous failure"));
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, brokenTask, failed);
        verify(failed).onFailure(any(IllegalStateException.class));

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), next);
        assertEquals(1, engineDeploys.size());
        engineDeploys.get(0).onResponse(mock(Predictable.class));
        verify(next).onResponse("successful");
    }

    /** An exception thrown by the caller's own listener after the attempt completed is not reported as a deploy failure. */
    public void testAutoDeploy_ListenerThrowsAfterCompletion_rethrows() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        MLModelCacheHelper.DeployAttempt deployed = new MLModelCacheHelper.DeployAttempt();
        cacheHelper.initModelState(modelId, MLModelState.DEPLOYING, FunctionName.REMOTE, List.of("node1"), false, deployed);
        cacheHelper.publishDeployedPredictor(modelId, mock(Predictable.class), deployed);
        ActionListener<String> listener = mock(ActionListener.class);
        doThrow(new IllegalStateException("thrown by the caller")).when(listener).onResponse(any());

        expectThrows(
            IllegalStateException.class,
            () -> manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), listener)
        );
        verify(listener, never()).onFailure(any());
    }

    /**
     * A predict on a cold cluster starts a local automatic deploy and a cluster-wide deploy of the same model on the
     * serving node, and the cluster-wide deploy replaces the automatic deploy's cache entry. When the automatic deploy
     * finishes first, it does not publish (its predictor may lack the cluster-wide deploy's settings): it releases its
     * predictor and completes, successfully, only once the cluster-wide deploy's predictor serves.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_autoDeployFinishingFirstWaitsForIt() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        assertEquals(2, engineDeploys.size());
        Predictable autoPredictor = mock(Predictable.class);
        Predictable clusterPredictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(autoPredictor);

        verify(autoPredictor).release();
        verify(autoPredictor, never()).close();
        verify(autoDeploy, never()).onResponse(any());
        verify(autoDeploy, never()).onFailure(any());
        assertFalse(cacheHelper.isModelDeployed(modelId));
        assertNull(cacheHelper.getPredictor(modelId));

        engineDeploys.get(1).onResponse(clusterPredictor);

        verify(clusterDeploy).onResponse("successful");
        verify(autoDeploy).onResponse("successful");
        verify(autoDeploy, never()).onFailure(any());
        assertSame(clusterPredictor, cacheHelper.getPredictor(modelId));
        verify(clusterPredictor, never()).release();
        verify(clusterPredictor, never()).close();
        assertEquals(1L, mlStats.getStat(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT).getValue());
    }

    /** As above, when the cluster-wide deploy finishes first: the automatic deploy releases its predictor and succeeds. */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_clusterDeployFinishingFirstServes() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        Predictable autoPredictor = mock(Predictable.class);
        Predictable clusterPredictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(clusterPredictor);
        verify(clusterDeploy).onResponse("successful");
        engineDeploys.get(0).onResponse(autoPredictor);

        verify(autoDeploy).onResponse("successful");
        verify(autoPredictor).release();
        verify(autoPredictor, never()).close();
        assertSame(clusterPredictor, cacheHelper.getPredictor(modelId));
        assertEquals(1L, mlStats.getStat(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT).getValue());
    }

    /**
     * As above, when the cluster-wide deploy fails after the automatic deploy finished: the automatic deploy and the
     * callers that joined it fail with the cluster-wide deploy's own failure, which is counted once, nothing is left in
     * the cache, and the next automatic deploy starts afresh.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_clusterDeployFailureFailsWaitingAutoDeploy() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> laterAutoDeploy = mock(ActionListener.class);
        ActionListener<String> nextAutoDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), laterAutoDeploy);
        Predictable autoPredictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(autoPredictor);
        RuntimeException clusterDeployFailure = new RuntimeException("cluster-wide deploy failed");
        engineDeploys.get(1).onFailure(clusterDeployFailure);

        verify(clusterDeploy).onFailure(same(clusterDeployFailure));
        verify(autoDeploy).onFailure(same(clusterDeployFailure));
        verify(laterAutoDeploy).onFailure(same(clusterDeployFailure));
        verify(autoDeploy, never()).onResponse(any());
        assertEquals(1L, mlStats.getStat(MLNodeLevelStat.ML_FAILURE_COUNT).getValue());
        verify(autoPredictor).release();
        verify(autoPredictor, never()).close();
        assertFalse(Arrays.asList(cacheHelper.getAllModels()).contains(modelId));
        assertEquals(0L, mlStats.getStat(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT).getValue());

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), nextAutoDeploy);
        assertEquals(3, engineDeploys.size());
        Predictable nextPredictor = mock(Predictable.class);
        engineDeploys.get(2).onResponse(nextPredictor);
        verify(nextAutoDeploy).onResponse("successful");
        assertSame(nextPredictor, cacheHelper.getPredictor(modelId));
    }

    /**
     * As above, when the cluster-wide deploy's getModel fails while the deploy pool is full: its failure cleanup is not
     * dropped with the rejected task, so the waiting automatic deploy and a caller that joined it fail too.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_getModelFailureWithFullDeployPoolFailsWaitingAutoDeploy() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> laterAutoDeploy = mock(ActionListener.class);
        RuntimeException getModelFailure = new RuntimeException("get model failed");

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        List<ActionListener<MLModel>> getModels = captureGetModels(manager);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), laterAutoDeploy);
        engineDeploys.get(0).onResponse(mock(Predictable.class));
        verify(autoDeploy, never()).onResponse(any());
        verify(autoDeploy, never()).onFailure(any());
        List<Boolean> submitted = new ArrayList<>();
        ExecutorService pool = fullPool(submitted);
        when(threadPool.executor(DEPLOY_THREAD_POOL)).thenReturn(pool);

        getModels.get(0).onFailure(getModelFailure);

        verify(clusterDeploy).onFailure(same(getModelFailure));
        verify(autoDeploy).onFailure(same(getModelFailure));
        verify(laterAutoDeploy).onFailure(same(getModelFailure));
        assertTrue(submitted.isEmpty());
        assertFalse(Arrays.asList(cacheHelper.getAllModels()).contains(modelId));
    }

    /** As above, when the model is undeployed while the finished automatic deploy waits: it fails as stale. */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_undeployFailsWaitingAutoDeploy() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        engineDeploys.get(0).onResponse(mock(Predictable.class));
        cacheHelper.removeModel(modelId);

        verify(autoDeploy).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(autoDeploy, never()).onResponse(any());

        Predictable clusterPredictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(clusterPredictor);
        verify(clusterDeploy).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(clusterPredictor).release();
        assertFalse(cacheHelper.isModelRunningOnNode(modelId));
    }

    /**
     * After a cluster-wide deploy takes over an unfinished automatic deploy, a new automatic deploy request joins that
     * automatic deploy instead of starting a third one, and completes with the cluster-wide deploy's outcome.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_newAutoDeployJoinsIt() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> laterAutoDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        engineDeploys.get(0).onResponse(mock(Predictable.class));
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), laterAutoDeploy);
        assertEquals(2, engineDeploys.size());
        verify(laterAutoDeploy, never()).onResponse(any());

        engineDeploys.get(1).onResponse(mock(Predictable.class));

        verify(autoDeploy).onResponse("successful");
        verify(laterAutoDeploy).onResponse("successful");
        verify(laterAutoDeploy, never()).onFailure(any());
    }

    /**
     * The automatic deploy builds its predictor after the cluster-wide deploy replaced its entry but before that deploy
     * wrote the model's guardrails, so its predictor has none. That predictor must never serve: the one that serves is
     * the cluster-wide deploy's, built with the guardrails.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_unguardedAutoDeployPredictorNeverServes() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModel guardedModel = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connectorId("connectorId")
            .guardrails(
                Guardrails
                    .builder()
                    .type("local_regex")
                    .inputGuardrail(LocalRegexGuardrail.builder().regex(new String[] { ".*secret.*" }).build())
                    .build()
            )
            .build();
        MLModelManager manager = managerWithRealCache(cacheHelper, guardedModel);
        List<ActionListener<MLModel>> modelFetches = captureGetModel(manager);
        List<ActionListener<Connector>> connectorFetches = new ArrayList<>();
        doAnswer(invocation -> {
            connectorFetches.add(invocation.getArgument(2));
            return null;
        }).when(manager).getConnector(eq("connectorId"), any(), any());
        List<Map<String, Object>> engineDeployParams = new ArrayList<>();
        List<ActionListener<Predictable>> engineDeploys = new ArrayList<>();
        doAnswer(invocation -> {
            engineDeployParams.add(invocation.getArgument(1));
            engineDeploys.add(invocation.getArgument(2));
            return null;
        }).when(mlEngine).deploy(any(MLModel.class), anyMap(), any(ActionListener.class));
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        modelFetches.get(0).onResponse(guardedModel.toBuilder().build());
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        connectorFetches.get(0).onResponse(httpConnector());
        assertFalse(engineDeployParams.get(0).containsKey(GUARDRAILS));
        Predictable autoPredictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(autoPredictor);

        modelFetches.get(1).onResponse(guardedModel.toBuilder().build());
        connectorFetches.get(1).onResponse(httpConnector());
        assertTrue(engineDeployParams.get(1).containsKey(GUARDRAILS));
        Predictable clusterPredictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(clusterPredictor);

        assertSame(clusterPredictor, cacheHelper.getPredictor(modelId));
        assertNotNull(cacheHelper.getMLGuard(modelId));
        verify(autoPredictor).release();
        verify(autoDeploy).onResponse("successful");
        verify(clusterDeploy).onResponse("successful");
    }

    /**
     * As above, when the taken-over automatic deploy fails: its callers fail, but the cluster-wide deploy that owns the
     * entry keeps running and still serves the model.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_autoDeployFailureKeepsClusterDeploy() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> laterAutoDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), laterAutoDeploy);
        engineDeploys.get(0).onFailure(new RuntimeException("auto deploy failed"));

        verify(autoDeploy).onFailure(any(RuntimeException.class));
        verify(laterAutoDeploy).onFailure(any(RuntimeException.class));
        assertTrue(cacheHelper.isModelRunningOnNode(modelId));
        Predictable clusterPredictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(clusterPredictor);
        verify(clusterDeploy).onResponse("successful");
        assertSame(clusterPredictor, cacheHelper.getPredictor(modelId));
    }

    /**
     * A failure that arrives after another attempt has deployed the model must not evict it. Here an explicit deploy
     * replaces the cache entry of an automatic deploy that is still fetching its connector; when that fetch later
     * fails, the explicit deploy's predictor stays loaded.
     */
    public void testAutoDeploy_LateFailureAfterSuccessfulDeploy_keepsDeployedModel() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModel remoteModel = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connectorId("connectorId")
            .build();
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModel);
        List<ActionListener<Connector>> connectorFetches = new ArrayList<>();
        doAnswer(invocation -> {
            connectorFetches.add(invocation.getArgument(2));
            return null;
        }).when(manager).getConnector(eq("connectorId"), any(), any());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> explicitDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), explicitDeploy);
        assertEquals(2, connectorFetches.size());
        connectorFetches.get(1).onResponse(httpConnector());
        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(predictor);
        verify(explicitDeploy).onResponse("successful");

        connectorFetches.get(0).onFailure(new RuntimeException("Failed to get connector"));

        verify(autoDeploy).onFailure(any(RuntimeException.class));
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(predictor, cacheHelper.getPredictor(modelId));
        verify(predictor, never()).close();
        verify(predictor, never()).release();
    }

    /**
     * After a failed automatic deploy, every waiting request sees the failure and the node is left clean, so a
     * retry deploys the model instead of being refused as a duplicate deploy task.
     */
    public void testAutoDeploy_FailureThenRetry_succeeds() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> first = mock(ActionListener.class);
        ActionListener<String> waiting = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), first);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), waiting);
        engineDeploys.get(0).onFailure(new RuntimeException("Fetching master key timed out."));

        verify(first).onFailure(any(RuntimeException.class));
        verify(waiting).onFailure(any(RuntimeException.class));
        assertFalse(cacheHelper.isModelRunningOnNode(modelId));
        assertNull(cacheHelper.getPredictor(modelId));

        ActionListener<String> retry = mock(ActionListener.class);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), retry);
        assertEquals(2, engineDeploys.size());
        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(predictor);

        verify(retry).onResponse("successful");
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(predictor, cacheHelper.getPredictor(modelId));
    }

    /**
     * A request that joins an in-flight automatic deploy is notified on the leader's thread, after the leader's thread
     * context has been restored. It must still see its own thread context, because the predict it goes on to run reads
     * the requesting user from there (for example for user-level rate limiting).
     */
    public void testAutoDeploy_JoinedRequestKeepsItsOwnThreadContext() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        String userKey = ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT;
        List<Object> leaderSaw = new ArrayList<>();
        List<Object> joinerSaw = new ArrayList<>();

        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "alice||");
            manager
                .deployModel(
                    modelId,
                    null,
                    null,
                    FunctionName.REMOTE,
                    false,
                    true,
                    localDeployTask(),
                    ActionListener.wrap(r -> leaderSaw.add(threadContext.getTransient(userKey)), e -> fail(e.getMessage()))
                );
        }
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "bob||");
            manager
                .deployModel(
                    modelId,
                    null,
                    null,
                    FunctionName.REMOTE,
                    false,
                    true,
                    localDeployTask(),
                    ActionListener.wrap(r -> joinerSaw.add(threadContext.getTransient(userKey)), e -> fail(e.getMessage()))
                );
        }
        assertEquals(1, engineDeploys.size());

        // The deploy completes on some other thread, in a context that belongs to neither request.
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "system||");
            engineDeploys.get(0).onResponse(mock(Predictable.class));
        }

        assertEquals(List.of("alice||"), leaderSaw);
        assertEquals(List.of("bob||"), joinerSaw);
    }

    /** As above, for a failed deploy: the failure reaches the joined request inline, still in its own thread context. */
    public void testAutoDeploy_JoinedRequestFailureKeepsItsOwnThreadContext() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        String userKey = ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT;
        List<Object> joinerSaw = new ArrayList<>();

        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "alice||");
            manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), mock(ActionListener.class));
        }
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "bob||");
            manager
                .deployModel(
                    modelId,
                    null,
                    null,
                    FunctionName.REMOTE,
                    false,
                    true,
                    localDeployTask(),
                    ActionListener.wrap(r -> fail("expected a failure"), e -> joinerSaw.add(threadContext.getTransient(userKey)))
                );
        }

        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "system||");
            engineDeploys.get(0).onFailure(new RuntimeException("deploy failed"));
        }

        assertEquals(List.of("bob||"), joinerSaw);
    }

    /**
     * A taken-over automatic deploy that waits is completed on the thread of the deploy that took it over, and still
     * sees its own thread context.
     */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_waitingAutoDeployKeepsItsOwnThreadContext() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        String userKey = ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT;
        List<Object> autoSaw = new ArrayList<>();
        List<Object> clusterSaw = new ArrayList<>();

        deployInContext(manager, userKey, "alice||", true, autoSaw);
        deployInContext(manager, userKey, "bob||", false, clusterSaw);
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "system||");
            engineDeploys.get(0).onResponse(mock(Predictable.class));
        }
        assertTrue(autoSaw.isEmpty());
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "system||");
            engineDeploys.get(1).onResponse(mock(Predictable.class));
        }

        assertEquals(List.of("alice||"), autoSaw);
        assertEquals(List.of("bob||"), clusterSaw);
    }

    /** As above, when an undeploy fails the waiting automatic deploy: its context does not leak into the undeploy's thread. */
    public void testDeploy_ExplicitDeployTakesOverAutoDeploy_failedWaiterDoesNotLeakItsThreadContext() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        String userKey = ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT;
        List<Object> autoSaw = new ArrayList<>();

        deployInContext(manager, userKey, "alice||", true, autoSaw);
        deployInContext(manager, userKey, "bob||", false, new ArrayList<>());
        engineDeploys.get(0).onResponse(mock(Predictable.class));
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, "undeploy||");
            cacheHelper.removeModel(modelId);
            assertEquals("undeploy||", threadContext.getTransient(userKey));
        }

        assertEquals(List.of("alice||"), autoSaw);
    }

    // Deploys in a context holding the given user and records the user each outcome of the deploy sees.
    private void deployInContext(MLModelManager manager, String userKey, String user, boolean autoDeploy, List<Object> saw) {
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putTransient(userKey, user);
            ActionListener<String> listener = ActionListener
                .wrap(r -> saw.add(threadContext.getTransient(userKey)), e -> saw.add(threadContext.getTransient(userKey)));
            manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, autoDeploy, localDeployTask(), listener);
        }
    }

    /**
     * One predict on a cold cluster can start two deploys on the same node: the coordinator's cluster-wide deploy and
     * the serving node's local auto-deploy. When both succeed, the first predictor published is kept and the second
     * attempt releases its own, instead of overwriting the first and leaking it.
     */
    public void testDeploy_TwoSuccessfulAttempts_keepFirstPredictorAndReleaseSecond() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> autoDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        assertEquals(2, engineDeploys.size());
        Predictable first = mock(Predictable.class);
        Predictable second = mock(Predictable.class);
        engineDeploys.get(1).onResponse(first);
        engineDeploys.get(0).onResponse(second);

        verify(autoDeploy).onResponse("successful");
        verify(clusterDeploy).onResponse("successful");
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(first, cacheHelper.getPredictor(modelId));
        verify(first, never()).close();
        verify(first, never()).release();
        verify(second).release();
        verify(second, never()).close();
        assertEquals(1L, mlStats.getStat(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT).getValue());
    }

    /**
     * The other order of the same overlap: the auto-deploy joins the entry the cluster-wide deploy created, deploys
     * first, and only then does the cluster-wide deploy fail. The entry was created by the failing attempt, but the
     * working predictor in it is not, so the failure must not evict it.
     */
    public void testDeploy_CreatorFailsAfterJoinedAttemptDeployed_keepsDeployedModel() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> autoDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(predictor);
        verify(autoDeploy).onResponse("successful");

        engineDeploys.get(0).onFailure(new RuntimeException("Fetching master key timed out."));

        verify(clusterDeploy).onFailure(any(RuntimeException.class));
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(predictor, cacheHelper.getPredictor(modelId));
        verify(predictor, never()).close();
        verify(predictor, never()).release();
    }

    /**
     * A deploy that outlives its cache entry must not publish into the replacement. Attempt A is still deploying when
     * the model is undeployed and B redeploys it; A finishes first. A's predictor is discarded and A fails, and B's
     * predictor is the one served once B finishes.
     */
    public void testDeploy_StaleAttemptCompletesBeforeRedeploy_keepsRedeployPredictor() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> staleDeploy = mock(ActionListener.class);
        ActionListener<String> redeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), staleDeploy);
        cacheHelper.removeModel(modelId);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), redeploy);
        assertEquals(2, engineDeploys.size());

        Predictable stalePredictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(stalePredictor);
        verify(staleDeploy).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(stalePredictor).release();
        verify(stalePredictor, never()).close();
        assertNull(cacheHelper.getPredictor(modelId));
        assertTrue(cacheHelper.isModelRunningOnNode(modelId));

        Predictable redeployPredictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(redeployPredictor);
        verify(redeploy).onResponse("successful");
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(redeployPredictor, cacheHelper.getPredictor(modelId));
        verify(redeployPredictor, never()).close();
        verify(redeployPredictor, never()).release();
    }

    /**
     * The other completion order: the redeploy finishes before the stale attempt. The stale attempt finds the model
     * deployed by the redeploy, closes its own predictor and leaves the redeploy's in place.
     */
    public void testDeploy_StaleAttemptCompletesAfterRedeploy_keepsRedeployPredictor() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> staleDeploy = mock(ActionListener.class);
        ActionListener<String> redeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), staleDeploy);
        cacheHelper.removeModel(modelId);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), redeploy);

        Predictable redeployPredictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(redeployPredictor);
        Predictable stalePredictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(stalePredictor);

        verify(redeploy).onResponse("successful");
        verify(staleDeploy).onResponse("successful");
        assertSame(redeployPredictor, cacheHelper.getPredictor(modelId));
        verify(redeployPredictor, never()).close();
        verify(redeployPredictor, never()).release();
        verify(stalePredictor).release();
        verify(stalePredictor, never()).close();
        assertEquals(1L, mlStats.getStat(MLNodeLevelStat.ML_DEPLOYED_MODEL_COUNT).getValue());
    }

    /**
     * An explicit deploy and an automatic deploy share an entry, and the entry's creator fails first, removing it.
     * The joined attempt must not recreate an empty entry and report success: it discards its predictor and fails,
     * and the node is left with no entry for the model.
     */
    public void testDeploy_CreatorFailsBeforeJoinedAttemptCompletes_doesNotRecreateEntry() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> clusterDeploy = mock(ActionListener.class);
        ActionListener<String> autoDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), clusterDeploy);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        engineDeploys.get(0).onFailure(new RuntimeException("Fetching master key timed out."));
        verify(clusterDeploy).onFailure(any(RuntimeException.class));

        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(predictor);

        verify(autoDeploy).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(autoDeploy, never()).onResponse(any());
        verify(predictor).release();
        verify(predictor, never()).close();
        assertFalse(cacheHelper.isModelRunningOnNode(modelId));
        assertFalse(Arrays.asList(cacheHelper.getAllModels()).contains(modelId));
    }

    /**
     * An automatic deploy in flight when the model is undeployed can only end in a discarded result, so a request that
     * arrives after the undeploy must not join it. It starts its own deploy and gets the model deployed, while the
     * callers that had joined the old attempt still get that attempt's result.
     */
    public void testAutoDeploy_UndeployedWhileInFlight_newRequestStartsFreshDeploy() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> staleLeader = mock(ActionListener.class);
        ActionListener<String> joinedStale = mock(ActionListener.class);
        ActionListener<String> afterUndeploy = mock(ActionListener.class);
        ActionListener<String> joinedFresh = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), staleLeader);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), joinedStale);
        cacheHelper.removeModel(modelId);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), afterUndeploy);
        assertEquals(2, engineDeploys.size());

        Predictable stalePredictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(stalePredictor);
        verify(staleLeader).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(joinedStale).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(stalePredictor).release();
        verify(stalePredictor, never()).close();

        // The old attempt finishing must not unregister the new one: a request arriving now still joins it.
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), joinedFresh);
        assertEquals(2, engineDeploys.size());

        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(1).onResponse(predictor);
        verify(afterUndeploy).onResponse("successful");
        verify(joinedFresh).onResponse("successful");
        assertTrue(cacheHelper.isModelDeployed(modelId));
        assertSame(predictor, cacheHelper.getPredictor(modelId));
        verify(predictor, never()).close();
        verify(predictor, never()).release();
    }

    /**
     * A stale automatic deploy completing must not clear the auto-deploy flag of the automatic deploy that replaced
     * it. Otherwise an explicit deploy arriving while the new one runs is refused as a duplicate deploy task, where it
     * would otherwise take over the entry.
     */
    public void testAutoDeploy_StaleAttemptCompletes_keepsReplacementAutoDeployFlag() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> staleDeploy = mock(ActionListener.class);
        ActionListener<String> autoDeploy = mock(ActionListener.class);
        ActionListener<String> explicitDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), staleDeploy);
        cacheHelper.removeModel(modelId);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), autoDeploy);
        engineDeploys.get(0).onResponse(mock(Predictable.class));
        verify(staleDeploy).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));

        assertTrue(cacheHelper.isAutoDeploying(modelId));
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), explicitDeploy);
        verify(explicitDeploy, never()).onFailure(any());
        assertEquals(3, engineDeploys.size());
    }

    /**
     * A deploy that fetched the model before it was undeployed, updated and redeployed must not write its stale
     * configuration into the redeploy's cache entry. Here the stale attempt's model has a batch limit of 10 and a rate
     * limiter; the redeployed model has a limit of 2 and none. The cache must keep the redeployed model's settings.
     */
    public void testDeploy_StaleAttemptFetchedOldModel_doesNotOverwriteRedeployConfig() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<MLModel>> modelFetches = captureGetModel(manager);
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        MLModel oldModel = remoteModelWithConnector()
            .toBuilder()
            .batchInferenceConfig(BatchInferenceConfig.builder().maxItemsPerRequest(10).build())
            .rateLimiter(MLRateLimiter.builder().limit("1").unit(TimeUnit.SECONDS).build())
            .build();
        MLModel updatedModel = remoteModelWithConnector()
            .toBuilder()
            .batchInferenceConfig(BatchInferenceConfig.builder().maxItemsPerRequest(2).build())
            .build();
        ActionListener<String> staleDeploy = mock(ActionListener.class);
        ActionListener<String> redeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), staleDeploy);
        cacheHelper.removeModel(modelId);
        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, false, localDeployTask(), redeploy);
        // Release the redeploy's model fetch first, so it is the first attempt to reach the engine: engineDeploys
        // index 0 is the redeploy's deploy and index 1 the stale attempt's, the reverse of modelFetches.
        modelFetches.get(1).onResponse(updatedModel);
        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(predictor);
        verify(redeploy).onResponse("successful");

        modelFetches.get(0).onResponse(oldModel);
        engineDeploys.get(1).onResponse(mock(Predictable.class));

        assertSame(predictor, cacheHelper.getPredictor(modelId));
        assertEquals(2, (int) cacheHelper.getModelInfo(modelId).getBatchInferenceConfig().getMaxItemsPerRequest());
        assertNull(cacheHelper.getRateLimiter(modelId));
    }

    /**
     * A deploy whose model fetch returns after the model was undeployed must not recreate a cache entry for it: its
     * writes are dropped, it fails as stale, and the node is left with no entry for the model.
     */
    public void testDeploy_UndeployedWhileFetchingModel_doesNotRecreateEntry() {
        MLModelCacheHelper cacheHelper = new MLModelCacheHelper(clusterService, settings);
        MLModelManager manager = managerWithRealCache(cacheHelper, remoteModelWithConnector());
        List<ActionListener<MLModel>> modelFetches = captureGetModel(manager);
        List<ActionListener<Predictable>> engineDeploys = captureEngineDeploys();
        ActionListener<String> staleDeploy = mock(ActionListener.class);

        manager.deployModel(modelId, null, null, FunctionName.REMOTE, false, true, localDeployTask(), staleDeploy);
        cacheHelper.removeModel(modelId);
        modelFetches
            .get(0)
            .onResponse(
                remoteModelWithConnector()
                    .toBuilder()
                    .rateLimiter(MLRateLimiter.builder().limit("1").unit(TimeUnit.SECONDS).build())
                    .modelInterface(Map.of("input", "{}"))
                    .build()
            );
        assertFalse(Arrays.asList(cacheHelper.getAllModels()).contains(modelId));

        Predictable predictor = mock(Predictable.class);
        engineDeploys.get(0).onResponse(predictor);

        verify(staleDeploy).onFailure(any(MLModelCacheHelper.StaleDeployAttemptException.class));
        verify(predictor).release();
        verify(predictor, never()).close();
        assertFalse(Arrays.asList(cacheHelper.getAllModels()).contains(modelId));
    }

    /** Holds every getModel call open so the test decides when each attempt's model fetch returns, and with what. */
    private List<ActionListener<MLModel>> captureGetModel(MLModelManager manager) {
        List<ActionListener<MLModel>> modelFetches = new ArrayList<>();
        doAnswer(invocation -> {
            modelFetches.add(invocation.getArgument(2));
            return null;
        }).when(manager).getModel(any(), any(), any());
        return modelFetches;
    }

    private MLModelManager managerWithRealCache(MLModelCacheHelper cacheHelper, MLModel remoteModel) {
        MLModelManager manager = spy(
            new MLModelManager(
                clusterService,
                scriptService,
                client,
                sdkClient,
                threadPool,
                xContentRegistry,
                modelHelper,
                settings,
                mlStats,
                mlCircuitBreakerService,
                mlIndicesHandler,
                mlTaskManager,
                cacheHelper,
                mlEngine,
                nodeHelper,
                mlFeatureEnabledSetting
            )
        );
        mock_client_ThreadContext(client, threadPool, threadContext);
        mock_threadpool(threadPool, taskExecutorService);
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(2);
            actionListener.onResponse(remoteModel.toBuilder().build());
            return null;
        }).when(manager).getModel(any(), any(), any());
        return manager;
    }

    private MLModel remoteModelWithConnector() {
        return MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connector(httpConnector())
            .build();
    }

    private Connector httpConnector() {
        return HttpConnector.builder().name("http").protocol(ConnectorProtocols.HTTP).credential(Map.of("key", "value")).build();
    }

    /** Holds every mlEngine.deploy call open so the test decides when, and how, each attempt finishes. */
    private List<ActionListener<Predictable>> captureEngineDeploys() {
        List<ActionListener<Predictable>> engineDeploys = new ArrayList<>();
        doAnswer(invocation -> {
            engineDeploys.add(invocation.getArgument(2));
            return null;
        }).when(mlEngine).deploy(any(MLModel.class), anyMap(), any(ActionListener.class));
        return engineDeploys;
    }

    private MLTask localDeployTask() {
        return MLTask
            .builder()
            .taskId(randomAlphaOfLength(10))
            .functionName(FunctionName.REMOTE)
            .taskType(MLTaskType.DEPLOY_MODEL)
            .state(MLTaskState.RUNNING)
            .workerNodes(List.of("node1"))
            .build();
    }

    /**
     * The rejection belongs to deploy only. A cache refresh answers 200 unconditionally before the async connector
     * lookup returns, so rejecting here would evict a model the caller was just told is fine - leaving the document
     * reading DEPLOYED with no cache entry and the node's deployed-model count permanently off.
     */
    public void testUpdateModelCache_McpBackedRemoteModelNotRejected() {
        ActionListener<String> listener = mock(ActionListener.class);
        mock_client_ThreadContext(client, threadPool, threadContext);
        doReturn(new String[] { "node1" }).when(modelManager).getWorkerNodes(any(), any());
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(1);
            actionListener.onResponse(mcpBackedModel(ConnectorProtocols.MCP_SSE));
            return null;
        }).when(modelManager).getModel(any(), any(ActionListener.class));

        modelManager.updateModelCache(modelId, listener);

        assertNoMcpRejection(listener);
    }

    /**
     * Controller deletion goes through undeployController, and DeleteControllerTransportAction treats any node
     * failure as an overall failure - so rejecting here would make a teardown that works today permanently fail.
     */
    public void testUndeployController_McpBackedRemoteModelNotRejected() {
        ActionListener<String> listener = mock(ActionListener.class);
        mock_client_ThreadContext(client, threadPool, threadContext);
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(true);
        doAnswer(invocation -> {
            ActionListener<MLModel> actionListener = invocation.getArgument(1);
            actionListener.onResponse(mcpBackedModel(ConnectorProtocols.MCP_STREAMABLE_HTTP));
            return null;
        }).when(modelManager).getModel(any(), any(ActionListener.class));

        modelManager.undeployController(modelId, listener);

        assertNoMcpRejection(listener);
    }

    private MLModel mcpBackedModel(String protocol) {
        return MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYED)
            .algorithm(FunctionName.REMOTE)
            .name(modelName)
            .version(version)
            .connector(
                McpConnector
                    .builder()
                    .name("mcp")
                    .protocol(protocol)
                    .url("https://api.openai.com/mcp")
                    .credential(Map.of("key", "value"))
                    .build()
            )
            .build();
    }

    /**
     * The non-deploy paths may still fail for unrelated reasons (there is no predictor for an MCP protocol), but
     * they must not raise the deploy-time rejection and must not evict the cache entry.
     */
    private void assertNoMcpRejection(ActionListener<String> listener) {
        verify(modelCacheHelper, never()).removeModel(modelId);
        verify(modelCacheHelper, never()).removeModelIfOwner(any(), any(), any());
        ArgumentCaptor<Exception> exception = ArgumentCaptor.forClass(Exception.class);
        verify(listener, atMost(1)).onFailure(exception.capture());
        for (Exception e : exception.getAllValues()) {
            assertFalse(String.valueOf(e.getMessage()).contains("is backed by an MCP connector"));
        }
    }

    /**
     * createConnector rethrows IllegalArgumentException deliberately - an unsupported or missing protocol is a bad
     * request. Wrapping every exception from the read would turn that 400 into a 500.
     */
    public void testGetConnector_illegalArgumentStaysBadRequest() throws IOException {
        GetResponse getResponse = prepareConnectorWithoutProtocol();
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(GetRequest.class), isA(ActionListener.class));
        mock_client_ThreadContext(client, threadPool, threadContext);
        ActionListener<Connector> listener = mock(ActionListener.class);

        modelManager.getConnector("connectorId", null, listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertEquals(RestStatus.BAD_REQUEST, ExceptionsHelper.status(captor.getValue()));
    }

    /** A stored connector document with no protocol, which makes createConnector raise IllegalArgumentException. */
    private GetResponse prepareConnectorWithoutProtocol() {
        BytesReference bytesReference = new BytesArray("{\"name\":\"no-protocol\"}");
        GetResult getResult = new GetResult(CommonValue.ML_CONNECTOR_INDEX, "connectorId", 1L, 1L, 1L, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }

    public void testDeployModel_ModelAlreadyDeployed() {
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(true);
        ActionListener<String> listener = mock(ActionListener.class);
        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);
        ArgumentCaptor<String> response = ArgumentCaptor.forClass(String.class);
        verify(listener).onResponse(response.capture());
        assertEquals("successful", response.getValue());
    }

    public void testDeployModel_ExceedMaxDeployedModel() {
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        String[] models = new String[100];
        for (int i = 0; i < 100; i++) {
            models[i] = "model" + i;
        }
        when(modelCacheHelper.getDeployedModels()).thenReturn(models);
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(models);
        ActionListener<String> listener = mock(ActionListener.class);
        modelManager.deployModel(modelId, modelContentHashValue, FunctionName.TEXT_EMBEDDING, true, false, mlTask, listener);
        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals("Exceed max local model per node limit", failure.getValue().getMessage());
    }

    public void testDeployModel_ThreadPoolException() {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        String[] nodes = new String[] { "node1", "node2" };
        mlTask.setWorkerNodes(List.of(nodes));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        mock_client_ThreadContext_Exception(client, threadPool, threadContext);
        ActionListener<String> listener = mock(ActionListener.class);
        FunctionName functionName = FunctionName.TEXT_EMBEDDING;

        modelManager.deployModel(modelId, modelContentHashValue, functionName, true, false, mlTask, listener);
        verify(modelCacheHelper).removeModelIfOwner(eq(modelId), notNull(), notNull());
        verify(mlStats).createCounterStatIfAbsent(eq(functionName), eq(ActionName.DEPLOY), eq(MLActionLevelStat.ML_ACTION_FAILURE_COUNT));
    }

    public void testDeployModel_FailedToRetrieveFirstModelChunks() {
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        testDeployModel_FailedToRetrieveModelChunks(false);
    }

    public void testDeployModel_FailedToRetrieveLastModelChunks() {
        when(modelCacheHelper.getLocalDeployedModels()).thenReturn(new String[] {});
        testDeployModel_FailedToRetrieveModelChunks(true);
    }

    public void testUndeployModel_NullModelIds_NoDeployedModel() {
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        Map<String, String> undeployModelStatus = modelManager.undeployModel(null);
        assertEquals(0, undeployModelStatus.size());
    }

    public void testUndeployModel_EmptyModelIds_DeployedModel() {
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] { modelId });
        when(modelCacheHelper.getFunctionName(modelId)).thenReturn(FunctionName.TEXT_EMBEDDING);
        Map<String, String> undeployModelStatus = modelManager.undeployModel(new String[] {});
        assertEquals(1, undeployModelStatus.size());
        assertTrue(undeployModelStatus.containsKey(modelId));
        assertEquals("undeployed", undeployModelStatus.get(modelId));
    }

    public void testUpdateModel_NullUpdatedFields() {
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        modelManager.updateModel(modelId, null, listener);
        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals("Updated fields is null or empty", failure.getValue().getMessage());
    }

    public void testUpdateModel_EmptyUpdatedFields() {
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        modelManager.updateModel(modelId, ImmutableMap.of(), listener);
        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals("Updated fields is null or empty", failure.getValue().getMessage());
    }

    public void testUpdateModel_ThreadPoolException() {
        mock_client_ThreadContext_Exception(client, threadPool, threadContext);
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        modelManager.updateModel(modelId, ImmutableMap.of(MLModel.MODEL_STATE_FIELD, MLModelState.DEPLOYED), listener);
        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals("failed to stashContext", failure.getValue().getMessage());
    }

    private void stubStoredModelState(String modelState) {
        GetResult getResult = modelState == null
            ? new GetResult(
                ML_MODEL_INDEX,
                modelId,
                SequenceNumbers.UNASSIGNED_SEQ_NO,
                SequenceNumbers.UNASSIGNED_PRIMARY_TERM,
                -1,
                false,
                null,
                null,
                null
            )
            : new GetResult(ML_MODEL_INDEX, modelId, 5, 2, 3, true, new BytesArray("{\"model_state\":\"" + modelState + "\"}"), null, null);
        doAnswer(invocation -> {
            ActionListener<GetResponse> getListener = invocation.getArgument(1);
            getListener.onResponse(new GetResponse(getResult));
            return null;
        }).when(client).get(any(GetRequest.class), any());
    }

    private void stubModelStateUpdate(Exception failure) {
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> updateListener = invocation.getArgument(1);
            if (failure != null) {
                updateListener.onFailure(failure);
            } else {
                updateListener
                    .onResponse(
                        new UpdateResponse(new ShardId(ML_MODEL_INDEX, "_na_", 0), modelId, 6, 2, 4, DocWriteResponse.Result.UPDATED)
                    );
            }
            return null;
        }).when(client).update(any(UpdateRequest.class), any());
    }

    private static final Map<String, Object> DEPLOY_FAILED_FIELDS = Map
        .of(MLModel.MODEL_STATE_FIELD, MLModelState.DEPLOY_FAILED, MLModel.CURRENT_WORKER_NODE_COUNT_FIELD, 0);

    public void testUpdateDeployStateUnlessUndeployed_UndeployedModelIsLeftAsIs() {
        stubStoredModelState("UNDEPLOYED");
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(client, never()).update(any(UpdateRequest.class), any());
        verify(onDone).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_WriteIsGatedOnTheRead() {
        stubStoredModelState("DEPLOYING");
        stubModelStateUpdate(null);
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        ArgumentCaptor<UpdateRequest> updateCaptor = ArgumentCaptor.forClass(UpdateRequest.class);
        verify(client).update(updateCaptor.capture(), any());
        UpdateRequest updateRequest = updateCaptor.getValue();
        assertEquals(5, updateRequest.ifSeqNo());
        assertEquals(2, updateRequest.ifPrimaryTerm());
        Map<String, Object> doc = updateRequest.doc().sourceAsMap();
        assertEquals("DEPLOY_FAILED", doc.get(MLModel.MODEL_STATE_FIELD));
        assertEquals(0, doc.get(MLModel.CURRENT_WORKER_NODE_COUNT_FIELD));
        assertNotNull(doc.get(MLModel.LAST_UPDATED_TIME_FIELD));
        verify(onDone).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_ConflictIsRetriedWithAFreshRead() {
        // A concurrent write from the sync up job or an update model call is not an undeploy, so the failure is still recorded
        stubStoredModelStates("DEPLOYING", "DEPLOYING");
        stubModelStateUpdates(versionConflict(), null);
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(client, times(2)).get(any(GetRequest.class), any());
        ArgumentCaptor<UpdateRequest> updateCaptor = ArgumentCaptor.forClass(UpdateRequest.class);
        verify(client, times(2)).update(updateCaptor.capture(), any());
        assertEquals("DEPLOY_FAILED", updateCaptor.getValue().doc().sourceAsMap().get(MLModel.MODEL_STATE_FIELD));
        assertEquals(6, updateCaptor.getValue().ifSeqNo());
        verify(onDone, times(1)).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_ConflictFromUndeployLeavesModelUndeployed() {
        stubStoredModelStates("DEPLOYING", "UNDEPLOYED");
        stubModelStateUpdates(versionConflict());
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(client, times(2)).get(any(GetRequest.class), any());
        verify(client, times(1)).update(any(UpdateRequest.class), any());
        verify(onDone, times(1)).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_ConflictRetriesAreBounded() {
        stubStoredModelStates("DEPLOYING");
        stubModelStateUpdates(versionConflict());
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(client, times(MLModelManager.DEPLOY_STATE_CONFLICT_RETRIES + 1)).update(any(UpdateRequest.class), any());
        verify(onDone, times(1)).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_PartialDeployKeepsUndeployed() {
        // A node finished before the undeploy cancelled the others: the partial result must not overwrite UNDEPLOYED either
        stubStoredModelState("UNDEPLOYED");
        Runnable onDone = mock(Runnable.class);

        modelManager
            .updateDeployStateUnlessUndeployed(
                modelId,
                null,
                Map.of(MLModel.MODEL_STATE_FIELD, MLModelState.PARTIALLY_DEPLOYED, MLModel.CURRENT_WORKER_NODE_COUNT_FIELD, 1),
                onDone
            );

        verify(client, never()).update(any(UpdateRequest.class), any());
        verify(onDone).run();
    }

    private VersionConflictEngineException versionConflict() {
        return new VersionConflictEngineException(new ShardId(ML_MODEL_INDEX, "_na_", 0), modelId, "version conflict");
    }

    /**
     * Each read returns the next stored state, with the sequence number going up by one per read. The last state repeats.
     */
    private void stubStoredModelStates(String... modelStates) {
        AtomicInteger reads = new AtomicInteger();
        doAnswer(invocation -> {
            int read = reads.getAndIncrement();
            String modelState = modelStates[Math.min(read, modelStates.length - 1)];
            GetResult getResult = new GetResult(
                ML_MODEL_INDEX,
                modelId,
                5 + read,
                2,
                3,
                true,
                new BytesArray("{\"model_state\":\"" + modelState + "\"}"),
                null,
                null
            );
            ActionListener<GetResponse> getListener = invocation.getArgument(1);
            getListener.onResponse(new GetResponse(getResult));
            return null;
        }).when(client).get(any(GetRequest.class), any());
    }

    /**
     * Each update fails with the next given exception, or succeeds for a null one. The last outcome repeats.
     */
    private void stubModelStateUpdates(Exception... failures) {
        AtomicInteger updates = new AtomicInteger();
        doAnswer(invocation -> {
            Exception failure = failures[Math.min(updates.getAndIncrement(), failures.length - 1)];
            ActionListener<UpdateResponse> updateListener = invocation.getArgument(1);
            if (failure != null) {
                updateListener.onFailure(failure);
            } else {
                updateListener
                    .onResponse(
                        new UpdateResponse(new ShardId(ML_MODEL_INDEX, "_na_", 0), modelId, 6, 2, 4, DocWriteResponse.Result.UPDATED)
                    );
            }
            return null;
        }).when(client).update(any(UpdateRequest.class), any());
    }

    public void testUpdateDeployStateUnlessUndeployed_UpdateFailure() {
        stubStoredModelState("DEPLOYING");
        stubModelStateUpdate(new RuntimeException("update failure"));
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(onDone).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_ModelDeleted() {
        stubStoredModelState(null);
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(client, never()).update(any(UpdateRequest.class), any());
        verify(onDone).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_ReadFailure() {
        doAnswer(invocation -> {
            ActionListener<GetResponse> getListener = invocation.getArgument(1);
            getListener.onFailure(new RuntimeException("read failure"));
            return null;
        }).when(client).get(any(GetRequest.class), any());
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(client, never()).update(any(UpdateRequest.class), any());
        verify(onDone).run();
    }

    public void testUpdateDeployStateUnlessUndeployed_ThreadPoolException() {
        mock_client_ThreadContext_Exception(client, threadPool, threadContext);
        Runnable onDone = mock(Runnable.class);

        modelManager.updateDeployStateUnlessUndeployed(modelId, null, DEPLOY_FAILED_FIELDS, onDone);

        verify(onDone).run();
    }

    public void testSyncModelWorkerNodes() {
        Map<String, Set<String>> modelWorkerNodes = ImmutableMap.of(modelId, ImmutableSet.of("node1"));
        modelManager.syncModelWorkerNodes(modelWorkerNodes);
        verify(modelCacheHelper).syncWorkerNodes(eq(modelWorkerNodes));
    }

    public void testSyncModelPlanningWorkerNodes() {
        DiscoveryNode localNode = new DiscoveryNode(
            "foo1",
            "node1",
            new TransportAddress(InetAddress.getLoopbackAddress(), 9300),
            Collections.emptyMap(),
            Collections.singleton(CLUSTER_MANAGER_ROLE),
            Version.CURRENT
        );

        Map<String, Set<String>> modelWorkerNodes = ImmutableMap.of(modelId, ImmutableSet.of("node1"));
        when(modelCacheHelper.getFunctionName(modelId)).thenReturn(FunctionName.TEXT_EMBEDDING);
        when(modelCacheHelper.getDeployToAllNodes(modelId)).thenReturn(true);
        DiscoveryNode[] planningWorkerNodes = new DiscoveryNode[] { localNode };
        when(nodeHelper.getEligibleNodes(FunctionName.TEXT_EMBEDDING)).thenReturn(planningWorkerNodes);
        modelManager.syncModelPlanningWorkerNodes(modelWorkerNodes);
        verify(modelCacheHelper)
            .syncPlanningWorkerNodes(
                Map.of(modelId, Arrays.stream(planningWorkerNodes).map(DiscoveryNode::getId).collect(Collectors.toSet()))
            );
    }

    public void testClearRoutingTable() {
        modelManager.clearRoutingTable();
        verify(modelCacheHelper).clearWorkerNodes();
    }

    public void testGetWorkerNodes() {
        String[] nodes = new String[] { "node1", "node2" };
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(nodes);
        String[] workerNodes = modelManager.getWorkerNodes(modelId, FunctionName.REMOTE);
        assertArrayEquals(nodes, workerNodes);
    }

    public void testGetWorkerNodes_Null() {
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(null);
        String[] workerNodes = modelManager.getWorkerNodes(modelId, FunctionName.REMOTE);
        assertNull(workerNodes);
    }

    public void testGetWorkerNodes_EmptyNodes() {
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(new String[] {});
        String[] workerNodes = modelManager.getWorkerNodes(modelId, FunctionName.REMOTE);
        assertEquals(0, workerNodes.length);
    }

    public void testGetWorkerNodes_FilterEligibleNodes() {
        String[] nodes = new String[] { "node1", "node2" };
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(nodes);

        String[] eligibleNodes = new String[] { "node1" };
        when(nodeHelper.filterEligibleNodes(any(), any())).thenReturn(eligibleNodes);
        String[] workerNodes = modelManager.getWorkerNodes(modelId, FunctionName.REMOTE, true);
        assertArrayEquals(eligibleNodes, workerNodes);
    }

    @Test
    public void updateModelCacheRefreshesCachedModelInfo() {
        MLModel model = MLModel
            .builder()
            .modelId(modelId)
            .name("test_model")
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .modelState(MLModelState.DEPLOYED)
            .batchInferenceConfig(BatchInferenceConfig.builder().maxItemsPerRequest(96).build())
            .build();
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(model);
            return null;
        }).when(modelManager).getModel(eq(modelId), any());
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(new String[] {});

        modelManager.updateModelCache(modelId, mock(ActionListener.class));

        verify(modelCacheHelper).setModelInfo(eq(modelId), eq(model));
    }

    public void testGetWorkerNodes_FilterEligibleNodes_Null() {
        expectedEx.expect(IllegalArgumentException.class);
        expectedEx.expectMessage("No eligible worker node found");
        String[] nodes = new String[] { "node1", "node2" };
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(nodes);

        when(nodeHelper.filterEligibleNodes(any(), any())).thenReturn(null);
        modelManager.getWorkerNodes(modelId, FunctionName.REMOTE, true);
    }

    public void testGetWorkerNodes_FilterEligibleNodes_Empty() {
        expectedEx.expect(IllegalArgumentException.class);
        expectedEx.expectMessage("No eligible worker node found");
        String[] nodes = new String[] { "node1", "node2" };
        when(modelCacheHelper.getWorkerNodes(anyString())).thenReturn(nodes);

        when(nodeHelper.filterEligibleNodes(any(), any())).thenReturn(new String[] {});
        modelManager.getWorkerNodes(modelId, FunctionName.REMOTE, true);
    }

    public void test_addModelWorkerNodes_success() {
        List<String> nodeIds = ImmutableList.of("node1", "node2");
        String[] modelIds = new String[] { "model1" };
        when(modelCacheHelper.getAllModels()).thenReturn(modelIds);
        modelManager.addModelWorkerNode("model1", "node0");
        modelManager.addModelWorkerNodes(nodeIds);
        verify(modelCacheHelper, times(3)).addWorkerNode(anyString(), anyString());
    }

    private void testDeployModel_FailedToRetrieveModelChunks(boolean lastChunk) {
        MLModelConfig modelConfig = TextEmbeddingModelConfig
            .builder()
            .modelType("bert")
            .frameworkType(TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS)
            .embeddingDimension(384)
            .build();
        model = MLModel
            .builder()
            .modelId(modelId)
            .modelState(MLModelState.DEPLOYING)
            .algorithm(FunctionName.TEXT_EMBEDDING)
            .name(modelName)
            .version(version)
            .totalChunks(2)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelConfig(modelConfig)
            .modelContentHash(modelContentHashValue)
            .modelContentSizeInBytes(modelContentSize)
            .build();
        String[] nodes = new String[] { "node1", "node2" };
        mlTask.setWorkerNodes(List.of(nodes));
        when(modelCacheHelper.isModelDeployed(modelId)).thenReturn(false);
        when(modelCacheHelper.getDeployedModels()).thenReturn(new String[] {});
        when(threadPool.executor(DEPLOY_THREAD_POOL)).thenReturn(taskExecutorService);
        mock_client_ThreadContext(client, threadPool, threadContext);
        if (lastChunk) {
            setUpMock_GetModelMeta_FailedToGetLastChunk(model);
        } else {
            setUpMock_GetModelMeta_FailedToGetFirstChunk(model);
        }

        ActionListener<String> listener = mock(ActionListener.class);
        FunctionName functionName = FunctionName.TEXT_EMBEDDING;

        modelManager.deployModel(modelId, modelContentHashValue, functionName, true, false, mlTask, listener);
        verify(modelCacheHelper).removeModelIfOwner(eq(modelId), notNull(), notNull());
        verify(mlStats).createCounterStatIfAbsent(eq(functionName), eq(ActionName.DEPLOY), eq(MLActionLevelStat.ML_ACTION_REQUEST_COUNT));
        verify(mlStats).getStat(eq(MLNodeLevelStat.ML_REQUEST_COUNT));
    }

    private void mock_client_index_ModelChunkFailure(Client client, String modelId) {
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            IndexResponse indexResponse = mock(IndexResponse.class);
            when(indexResponse.getId()).thenReturn(modelId);
            listener.onResponse(indexResponse);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("index failure"));
            return null;
        }).when(client).index(any(), any());
    }

    private void setUpMock_GetModel(MLModel model) {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(model);
            return null;
        }).when(modelManager).getModel(any(), any());
    }

    private void setUpMock_GetModelChunks(MLModel model) {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(model);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(modelChunk0);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(modelChunk1);
            return null;
        }).when(modelManager).getModel(any(), any());
    }

    private void setUpMock_GetModelMeta_FailedToGetFirstChunk(MLModel model) {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(model);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Failed to get model"));
            return null;
        }).when(modelManager).getModel(any(), any());
    }

    private void setUpMock_GetModelMeta_FailedToGetLastChunk(MLModel model) {
        doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(model);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onResponse(modelChunk0);
            return null;
        }).doAnswer(invocation -> {
            ActionListener<MLModel> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Failed to get model"));
            return null;
        }).when(modelManager).getModel(any(), any());
    }

    private void setUpMock_DownloadModelFileFailure() {
        doAnswer(invocation -> {
            ActionListener<Map<String, Object>> listener = invocation.getArgument(6);
            listener.onFailure(new RuntimeException("downloadAndSplit failure"));
            return null;
        }).when(modelHelper).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
    }

    private void setUpMock_DownloadModelFile(String[] chunks, Long modelContentSize) {
        doAnswer(invocation -> {
            ActionListener<Map<String, Object>> listener = invocation.getArgument(6);
            Map<String, Object> result = new HashMap<>();
            result.put(MODEL_SIZE_IN_BYTES, modelContentSize);
            result.put(CHUNK_FILES, Arrays.asList(chunks[0], chunks[1]));
            result.put(MODEL_FILE_HASH, randomAlphaOfLength(10));
            listener.onResponse(result);
            return null;
        }).when(modelHelper).downloadAndSplit(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Mock
    private IndexResponse indexResponse;

    @Mock
    private UpdateResponse updateResponse;

    private String[] createTempChunkFiles() throws IOException {
        String tmpFolder = randomAlphaOfLength(10);
        String newChunk0 = chunk0.substring(0, chunk0.length() - 2) + "/" + tmpFolder + "/0";
        String newChunk1 = chunk1.substring(0, chunk1.length() - 2) + "/" + tmpFolder + "/1";
        copyFile(chunk0, newChunk0);
        copyFile(chunk1, newChunk1);
        return new String[] { newChunk0, newChunk1 };
    }

    public void testRegisterModelMeta() {
        setupForModelMeta();
        mock_MLIndicesHandler_initModelIndex(mlIndicesHandler, true);
        mock_client_index(client, modelId);
        MLRegisterModelMetaInput registerModelMetaInput = prepareRequest();
        modelManager.registerModelMeta(registerModelMetaInput, actionListener);
        ArgumentCaptor<String> argumentCaptor = ArgumentCaptor.forClass(String.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
    }

    public void testRegisterModelMeta_FailedToInitIndex() {
        setupForModelMeta();
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new Exception("Init Index Failed"));
            return null;
        }).when(client).index(any(), any());
        MLRegisterModelMetaInput registerModelMetaInput = prepareRequest();
        modelManager.registerModelMeta(registerModelMetaInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
    }

    public void testRegisterModelMeta_FailedToInitIndexIfPresent() {
        setupForModelMeta();
        doAnswer(invocation -> {
            ActionListener<Boolean> actionListener = invocation.getArgument(0);
            actionListener.onFailure(new Exception("initModelIndexIfAbsent Failed"));
            return null;
        }).when(mlIndicesHandler).initModelIndexIfAbsent(any());
        MLRegisterModelMetaInput mlUploadInput = prepareRequest();
        modelManager.registerModelMeta(mlUploadInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
    }

    public void testRegisterModelMeta_NoResponseToInitIndex() {
        setupForModelMeta();
        doAnswer(invocation -> {
            ActionListener<Boolean> actionListener = invocation.getArgument(0);
            actionListener.onResponse(false);
            return null;
        }).when(mlIndicesHandler).initModelIndexIfAbsent(any());
        MLRegisterModelMetaInput mlUploadInput = prepareRequest();
        modelManager.registerModelMeta(mlUploadInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("No response to create ML Model index", argumentCaptor.getValue().getMessage());
    }

    public void test_trackPredictDuration_sync() {
        Supplier<String> mockResult = () -> {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return "test";
        };
        String modelId = "test_model";
        modelManager.trackPredictDuration(modelId, mockResult);
        ArgumentCaptor<String> modelIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Double> durationCaptor = ArgumentCaptor.forClass(Double.class);
        verify(modelCacheHelper).addModelInferenceDuration(modelIdCaptor.capture(), durationCaptor.capture());
        assert modelIdCaptor.getValue().equals(modelId);
        assert durationCaptor.getValue() > 0;
    }

    public void test_trackPredictDuration_async() {
        String modelId = "test_model";
        long startTime = System.nanoTime();
        modelManager.trackPredictDuration(modelId, startTime);
        ArgumentCaptor<String> modelIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Double> durationCaptor = ArgumentCaptor.forClass(Double.class);
        verify(modelCacheHelper).addModelInferenceDuration(modelIdCaptor.capture(), durationCaptor.capture());
        assert modelIdCaptor.getValue().equals(modelId);
        assert durationCaptor.getValue() > 0;
    }

    @Test
    public void connectorAddressValidator_followsThePrivateAddressSetting() throws Exception {
        when(mlFeatureEnabledSetting.isConnectorPrivateIpEnabled()).thenReturn(false);
        assertThrows(
            IllegalArgumentException.class,
            () -> modelManager.connectorAddressValidator().validate("https://10.0.0.1/v1", "https", "10.0.0.1", 443)
        );

        when(mlFeatureEnabledSetting.isConnectorPrivateIpEnabled()).thenReturn(true);
        InetAddress[] addresses = modelManager.connectorAddressValidator().validate("https://10.0.0.1/v1", "https", "10.0.0.1", 443);

        assertArrayEquals(new InetAddress[] { InetAddress.getByName("10.0.0.1") }, addresses);
    }

    @Test
    public void testSetUpParameterMap_includesSecurityPatterns() throws Exception {
        String modelId = "test-model-id";
        String tenantId = "test-tenant";

        Method method = MLModelManager.class.getDeclaredMethod("setUpParameterMap", String.class, String.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) method.invoke(modelManager, modelId, tenantId);

        assertNotNull(params);
        assertTrue(params.containsKey(CONNECTOR_TRUSTED_PRIVATE_ENDPOINTS));
        assertTrue(params.containsKey(CONNECTOR_RESTRICTED_IP_PATTERNS));
    }

    @Test
    public void testSetUpParameterMap_legacyActionUrlOriginFollowsTheSettingAfterDeploy() throws Exception {
        Method method = MLModelManager.class.getDeclaredMethod("setUpParameterMap", String.class, String.class);
        method.setAccessible(true);
        when(mlFeatureEnabledSetting.isLegacyActionUrlOriginEnabled()).thenReturn(true);

        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) method.invoke(modelManager, "test-model-id", "test-tenant");
        BooleanSupplier legacyActionUrlOriginEnabled = (BooleanSupplier) params.get(LEGACY_ACTION_URL_ORIGIN_ENABLED);

        assertTrue(legacyActionUrlOriginEnabled.getAsBoolean());
        // The deployed model sees the change without being redeployed.
        when(mlFeatureEnabledSetting.isLegacyActionUrlOriginEnabled()).thenReturn(false);
        assertFalse(legacyActionUrlOriginEnabled.getAsBoolean());
    }

    private void setupForModelMeta() {
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        doAnswer(invocation -> {
            ActionListener<Boolean> actionListener = invocation.getArgument(0);
            actionListener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initModelIndexIfAbsent(any());
    }

    private MLRegisterModelMetaInput prepareRequest() {
        MLRegisterModelMetaInput input = MLRegisterModelMetaInput
            .builder()
            .name("Model Name")
            .modelGroupId("1")
            .description("Custom Model Test")
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .functionName(FunctionName.BATCH_RCF)
            .modelContentHashValue("14555")
            .modelContentSizeInBytes(1000L)
            .modelConfig(
                new TextEmbeddingModelConfig(
                    "CUSTOM",
                    123,
                    TextEmbeddingModelConfig.FrameworkType.SENTENCE_TRANSFORMERS,
                    "all config",
                    null,
                    TextEmbeddingModelConfig.PoolingMode.MEAN,
                    true,
                    512
                )
            )
            .totalChunks(2)
            .isHidden(true)
            .build();
        return input;
    }

    private MLRegisterModelInput mockPretrainedInput() {
        return MLRegisterModelInput
            .builder()
            .modelName(modelName)
            .version(version)
            .modelGroupId("modelGroupId")
            .modelFormat(modelFormat)
            .functionName(FunctionName.SPARSE_ENCODING)
            .isHidden(true)
            .build();
    }

    private MLRegisterModelInput mockRemoteModelInput(boolean isHidden) {
        return MLRegisterModelInput
            .builder()
            .modelName(modelName)
            .version(version)
            .modelGroupId("modelGroupId")
            .modelFormat(modelFormat)
            .functionName(FunctionName.REMOTE)
            .isHidden(isHidden)
            .deployModel(true)
            .build();
    }

    public GetResponse prepareMLModelGroup() throws IOException {
        MLModelGroup mlModelGroup = MLModelGroup
            .builder()
            .modelGroupId("test_id")
            .name("modelGroup")
            .description("this is an example description")
            .latestVersion(1)
            .access("private")
            .build();
        XContentBuilder content = mlModelGroup.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult("indexName", "111", 111l, 111l, 111l, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }
}
