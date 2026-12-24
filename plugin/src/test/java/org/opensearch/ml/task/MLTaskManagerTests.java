/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.task;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.CommonValue.ML_JOBS_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_TASK_INDEX;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.ExpectedException;
import org.mockito.ArgumentCaptor;
import org.opensearch.action.DocWriteRequest;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexAction;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.WriteRequest;
import org.opensearch.action.update.UpdateAction;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.index.Index;
import org.opensearch.core.index.shard.ShardId;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.index.engine.VersionConflictEngineException;
import org.opensearch.index.get.GetResult;
import org.opensearch.jobscheduler.spi.schedule.IntervalSchedule;
import org.opensearch.ml.common.MLTask;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.common.MLTaskType;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.jobs.MLJobParameter;
import org.opensearch.ml.jobs.MLJobType;
import org.opensearch.ml.plugin.PluginClient;
import org.opensearch.ml.plugin.TestPluginSubject;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableMap;

public class MLTaskManagerTests extends OpenSearchTestCase {
    MLTaskManager mlTaskManager;
    MLTask mlTask;
    Client client;
    private SdkClient sdkClient;
    ThreadPool threadPool;
    ExecutorService executorService;
    ThreadContext threadContext;
    MLIndicesHandler mlIndicesHandler;
    private NamedXContentRegistry xContentRegistry;
    IndexResponse indexResponse;

    @Rule
    public ExpectedException expectedEx = ExpectedException.none();

    @Before
    public void setup() {
        this.client = mock(Client.class);
        sdkClient = SdkClientFactory.createSdkClient(client, NamedXContentRegistry.EMPTY, Collections.emptyMap());
        this.threadPool = mock(ThreadPool.class);
        this.executorService = mock(ExecutorService.class);
        Settings settings = Settings.builder().build();
        threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(threadPool.executor(anyString())).thenReturn(executorService);
        doAnswer(invocation -> {
            Runnable runnable = invocation.getArgument(0);
            runnable.run();
            return null;
        }).when(executorService).execute(any(Runnable.class));

        this.mlIndicesHandler = mock(MLIndicesHandler.class);
        this.mlTaskManager = spy(new MLTaskManager(client, sdkClient, threadPool, mlIndicesHandler));
        this.mlTask = MLTask
            .builder()
            .taskId("task id")
            .taskType(MLTaskType.PREDICTION)
            .createTime(Instant.now())
            .state(MLTaskState.CREATED)
            .build();
        indexResponse = new IndexResponse(new ShardId(ML_TASK_INDEX, "_na_", 0), "AGENT_ID", 1, 0, 2, true);
    }

    public void testAdd() {
        expectedEx.expect(IllegalArgumentException.class);
        expectedEx.expectMessage("Duplicate taskId");
        mlTaskManager.add(mlTask);
        Assert.assertTrue(mlTaskManager.contains(mlTask.getTaskId()));
        mlTaskManager.add(mlTask);
    }

    public void testUpdateMLTaskWithNullOrEmptyMap() {
        mlTaskManager.add(mlTask);
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        mlTaskManager.updateMLTask(mlTask.getTaskId(), null, new HashMap<>(), listener, 0, false);
        verify(client, never()).update(any(), any());
        verify(listener, times(1)).onFailure(any());

        mlTaskManager.updateMLTask(mlTask.getTaskId(), null, new HashMap<>(), listener, 0, false);
        verify(client, never()).update(any(), any());
        verify(listener, times(2)).onFailure(any());
    }

    public void testUpdateMLTask_NonExistingTask() {
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        mlTaskManager.updateMLTask(mlTask.getTaskId(), null, new HashMap<>(), listener, 0, false);
        verify(client, never()).update(any(), any());
        verify(listener, times(1)).onFailure(argumentCaptor.capture());
        assertEquals("Can't find task in cache: task id", argumentCaptor.getValue().getMessage());
    }

    public void testUpdateMLTask_NoSemaphore() {
        MLTask asyncMlTask = mlTask.toBuilder().async(true).build();
        mlTaskManager.add(asyncMlTask);

        doAnswer(invocation -> {
            ActionListener<UpdateResponse> actionListener = invocation.getArgument(1);
            ShardId shardId = new ShardId(new Index("indexName", "uuid"), 1);
            UpdateResponse output = new UpdateResponse(shardId, "taskId", 1, 1, 1, DocWriteResponse.Result.CREATED);
            actionListener.onResponse(output);
            return null;
        }).when(client).update(any(UpdateRequest.class), any());

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        mlTaskManager
            .updateMLTask(asyncMlTask.getTaskId(), null, ImmutableMap.of(MLTask.ERROR_FIELD, "test error"), ActionListener.wrap(r -> {
                ActionListener<UpdateResponse> listener = mock(ActionListener.class);
                mlTaskManager.updateMLTask(asyncMlTask.getTaskId(), null, new HashMap<>(), listener, 0, false);
                verify(client, times(1)).update(any(), any());
                verify(listener, times(1)).onFailure(argumentCaptor.capture());
                assertEquals("Other updating request not finished yet", argumentCaptor.getValue().getMessage());
            }, Assert::assertNull), 0, false);
    }

    public void testUpdateMLTask_FailedToUpdate() {
        MLTask asyncMlTask = mlTask.toBuilder().async(true).build();
        mlTaskManager.add(asyncMlTask);

        String errorMessage = "Failed to update data object in index .plugins-ml-task";
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> actionListener = invocation.getArgument(1);
            actionListener.onFailure(new RuntimeException(errorMessage));
            return null;
        }).when(client).update(any(UpdateRequest.class), any());

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        mlTaskManager.updateMLTask(asyncMlTask.getTaskId(), null, ImmutableMap.of(MLTask.ERROR_FIELD, "test error"), listener, 0, false);
        verify(client, times(1)).update(any(), any());
        verify(listener, times(1)).onFailure(argumentCaptor.capture());
        assertEquals(errorMessage, argumentCaptor.getValue().getMessage());
    }

    public void testUpdateMLTask_ThrowException() {
        MLTask asyncMlTask = mlTask.toBuilder().async(true).build();
        mlTaskManager.add(asyncMlTask);

        String errorMessage = "test error message";
        doThrow(new RuntimeException(errorMessage)).when(client).update(any(UpdateRequest.class), any());

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        mlTaskManager.updateMLTask(asyncMlTask.getTaskId(), null, ImmutableMap.of(MLTask.ERROR_FIELD, "test error"), listener, 0, true);
        verify(client, times(1)).update(any(), any());
        verify(listener, times(1)).onFailure(argumentCaptor.capture());
        assertEquals(errorMessage, argumentCaptor.getValue().getMessage());
    }

    public void testRemove() {
        mlTaskManager.add(mlTask);
        Assert.assertTrue(mlTaskManager.contains(mlTask.getTaskId()));
        mlTaskManager.remove(mlTask.getTaskId());
        Assert.assertFalse(mlTaskManager.contains(mlTask.getTaskId()));
    }

    public void testRemove_NonExistingTask() {
        Assert.assertFalse(mlTaskManager.contains(mlTask.getTaskId()));
        mlTaskManager.remove(mlTask.getTaskId());
        Assert.assertFalse(mlTaskManager.contains(mlTask.getTaskId()));
    }

    public void testGetTask() {
        mlTaskManager.add(mlTask);
        Assert.assertTrue(mlTaskManager.contains(mlTask.getTaskId()));
        MLTask task = mlTaskManager.getMLTask(this.mlTask.getTaskId());
        Assert.assertEquals(mlTask, task);
    }

    public void testGetTask_NonExisting() {
        Assert.assertFalse(mlTaskManager.contains(mlTask.getTaskId()));
        MLTask task = mlTaskManager.getMLTask(this.mlTask.getTaskId());
        Assert.assertNull(task);
    }

    public void testGetRunningTaskCount() {
        MLTask task1 = MLTask.builder().taskId("1").state(MLTaskState.CREATED).build();
        MLTask task2 = MLTask.builder().taskId("2").state(MLTaskState.RUNNING).build();
        MLTask task3 = MLTask.builder().taskId("3").state(MLTaskState.FAILED).build();
        MLTask task4 = MLTask.builder().taskId("4").state(MLTaskState.COMPLETED).build();
        MLTask task5 = MLTask.builder().taskId("5").state(null).build();
        mlTaskManager.add(task1);
        mlTaskManager.add(task2);
        mlTaskManager.add(task3);
        mlTaskManager.add(task4);
        mlTaskManager.add(task5);
        Assert.assertEquals(1, mlTaskManager.getRunningTaskCount());
    }

    public void testClear() {
        MLTask task1 = MLTask.builder().taskId("1").state(MLTaskState.CREATED).build();
        MLTask task2 = MLTask.builder().taskId("2").state(MLTaskState.RUNNING).build();
        MLTask task3 = MLTask.builder().taskId("3").state(MLTaskState.FAILED).build();
        MLTask task4 = MLTask.builder().taskId("4").state(MLTaskState.COMPLETED).build();
        mlTaskManager.add(task1);
        mlTaskManager.add(task2);
        mlTaskManager.add(task3);
        mlTaskManager.add(task4);
        mlTaskManager.clear();
        Assert.assertFalse(mlTaskManager.contains(task1.getTaskId()));
        Assert.assertFalse(mlTaskManager.contains(task2.getTaskId()));
        Assert.assertFalse(mlTaskManager.contains(task3.getTaskId()));
        Assert.assertFalse(mlTaskManager.contains(task4.getTaskId()));
    }

    public void testCreateMlTask_InitIndexReturnFalse() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(false);
            return null;
        }).when(mlIndicesHandler).initMLTaskIndex(any(ActionListener.class));

        ActionListener listener = mock(ActionListener.class);
        mlTaskManager.createMLTask(mlTask, listener);
        verify(listener).onFailure(any());
    }

    public void testCreateMlTask_IndexException() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLTaskIndex(any(ActionListener.class));

        String errorMessage = "test error message";
        doThrow(new RuntimeException(errorMessage)).when(client).index(any(), any());
        ActionListener listener = mock(ActionListener.class);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        mlTaskManager.createMLTask(mlTask, listener);
        verify(listener).onFailure(argumentCaptor.capture());
        assertEquals(errorMessage, argumentCaptor.getValue().getMessage());
    }

    public void testCreateMlTask_IndexCallThrows() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLTaskIndex(any(ActionListener.class));

        String errorMessage = "test error message";
        doThrow(new RuntimeException(errorMessage)).when(client).index(any(), any());
        ActionListener listener = mock(ActionListener.class);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        mlTaskManager.createMLTask(mlTask, listener);
        verify(listener).onFailure(argumentCaptor.capture());
        assertEquals(errorMessage, argumentCaptor.getValue().getMessage());
    }

    public void testWritesRunAsPluginSubject() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLTaskIndex(any(ActionListener.class));
        List<String> actionsAsSubject = new ArrayList<>();
        doAnswer(invocation -> {
            if (TestPluginSubject.runsAsSubject(threadContext)) {
                actionsAsSubject.add("index");
            }
            ActionListener<IndexResponse> listener = invocation.getArgument(2);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).execute(eq(IndexAction.INSTANCE), any(), any());
        doAnswer(invocation -> {
            if (TestPluginSubject.runsAsSubject(threadContext)) {
                actionsAsSubject.add("update");
            }
            ActionListener<UpdateResponse> listener = invocation.getArgument(2);
            listener.onResponse(mock(UpdateResponse.class));
            return null;
        }).when(client).execute(eq(UpdateAction.INSTANCE), any(), any());
        PluginClient pluginClient = TestPluginSubject.pluginClient(client);
        MLTaskManager taskManager = new MLTaskManager(
            pluginClient,
            SdkClientFactory.createSdkClient(pluginClient, NamedXContentRegistry.EMPTY, Collections.emptyMap()),
            threadPool,
            mlIndicesHandler
        );

        taskManager.createMLTask(mlTask, ActionListener.wrap(r -> {}, e -> fail("unexpected failure: " + e)));
        taskManager
            .updateMLTaskDirectly(
                "task id",
                Map.of(MLTask.STATE_FIELD, MLTaskState.COMPLETED),
                ActionListener.wrap(r -> {}, e -> fail("unexpected failure: " + e))
            );

        assertEquals(List.of("index", "update"), actionsAsSubject);
    }

    public void testGetAllTaskIds() {
        MLTask task1 = MLTask.builder().taskId("1").state(MLTaskState.CREATED).build();
        MLTask task2 = MLTask.builder().taskId("2").state(MLTaskState.CREATED).build();
        mlTaskManager.add(task1);
        mlTaskManager.add(task2);

        String[] taskIds = mlTaskManager.getAllTaskIds();
        assertEquals(taskIds.length, 2);
        assertNotEquals(taskIds, mlTaskManager.getAllTaskIds());
    }

    public void testCheckLimitAndAddRunningTask() {
        MLTask task1 = MLTask.builder().taskId("1").taskType(MLTaskType.REGISTER_MODEL).state(MLTaskState.CREATED).build();
        MLTask task2 = MLTask.builder().taskId("2").taskType(MLTaskType.REGISTER_MODEL).state(MLTaskState.CREATED).build();
        int limit = 1;
        mlTaskManager.checkLimitAndAddRunningTask(task1, limit);
        MLTask mlTask = mlTaskManager.getMLTask("1");
        assertEquals(MLTaskState.RUNNING, mlTask.getState());

        try {
            mlTaskManager.checkLimitAndAddRunningTask(task2, limit);
        } catch (Exception e) {
            assertEquals("exceed max running task limit", e.getMessage());
        }

        mlTaskManager.remove(task1.getTaskId());
        assertEquals(0, mlTaskManager.getRunningTaskCount());
        mlTaskManager.checkLimitAndAddRunningTask(task2, limit);
    }

    public void testMLTaskCache() {
        MLTask task = MLTask.builder().taskId("1").taskType(MLTaskType.REGISTER_MODEL).state(MLTaskState.CREATED).build();
        String node1 = "node1_id";
        String node2 = "node2_id";
        mlTaskManager.add(task, Arrays.asList(node1, node2));
        MLTaskCache mlTaskCache = mlTaskManager.getMLTaskCache(task.getTaskId());
        assertNotNull(mlTaskCache);
        assertEquals(task, mlTaskCache.getMlTask());
        assertFalse(mlTaskCache.hasError());

        Set<String> workNodes = mlTaskManager.getWorkNodes(task.getTaskId());
        assertEquals(2, workNodes.size());
        assertTrue(workNodes.contains(node1));
        assertTrue(workNodes.contains(node2));

        String wrongTaskId = "wrong_task_id";
        assertNull(mlTaskManager.getWorkNodes(wrongTaskId));

        String error = "error_message1";
        mlTaskManager.addNodeError(task.getTaskId(), node1, error);
        mlTaskManager.addNodeError(wrongTaskId, node1, error);

        assertNull(mlTaskManager.getMLTaskCache(wrongTaskId));
        assertTrue(mlTaskCache.hasError());
        assertFalse(mlTaskCache.allNodeFailed());
        assertEquals("{node1_id=error_message1}", mlTaskManager.getMLTaskCache(task.getTaskId()).getErrors().toString());

        mlTaskManager.addNodeError(task.getTaskId(), node2, error);
        assertTrue(mlTaskCache.allNodeFailed());
    }

    public void testStartTaskPollingJob() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.startTaskPollingJob();

        ArgumentCaptor<IndexRequest> indexRequestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(indexRequestCaptor.capture(), any());

        IndexRequest capturedRequest = indexRequestCaptor.getValue();
        assertEquals(ML_JOBS_INDEX, capturedRequest.index());
        assertNotNull(capturedRequest.id());
        assertEquals(WriteRequest.RefreshPolicy.IMMEDIATE, capturedRequest.getRefreshPolicy());
    }

    public void testStartTaskPollingJob_IndexException() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        String errorMessage = "Failed to index task polling job";
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException(errorMessage));
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.startTaskPollingJob();

        verify(client).index(any(), any());
    }

    public void testStartStatsCollectorJob() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.indexStatsCollectorJob(true);

        ArgumentCaptor<IndexRequest> indexRequestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(indexRequestCaptor.capture(), any());

        IndexRequest capturedRequest = indexRequestCaptor.getValue();
        assertEquals(ML_JOBS_INDEX, capturedRequest.index());
        assertEquals(MLJobType.STATS_COLLECTOR.name(), capturedRequest.id());
        assertEquals(WriteRequest.RefreshPolicy.IMMEDIATE, capturedRequest.getRefreshPolicy());
    }

    public void testStartStatsCollectorJob_IndexException() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        String errorMessage = "Failed to index stats collector job";
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException(errorMessage));
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.indexStatsCollectorJob(true);

        verify(client).index(any(), any());
    }

    public void testUpsertMemoryRetentionJob() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.upsertMemoryRetentionJob(1);

        ArgumentCaptor<IndexRequest> indexRequestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(indexRequestCaptor.capture(), any());

        IndexRequest capturedRequest = indexRequestCaptor.getValue();
        assertEquals(ML_JOBS_INDEX, capturedRequest.index());
        assertEquals(MLJobType.MEMORY_RETENTION.name(), capturedRequest.id());
        // The upsert path must use INDEX (version-bumping) rather than CREATE so JobScheduler reschedules.
        assertEquals(DocWriteRequest.OpType.INDEX, capturedRequest.opType());
        assertEquals(WriteRequest.RefreshPolicy.IMMEDIATE, capturedRequest.getRefreshPolicy());
        // The caller's interval must actually be serialized into the persisted schedule (guards against a hardcoded value).
        assertEquals(1, extractScheduleIntervalPeriod(capturedRequest));
    }

    @SuppressWarnings("unchecked")
    private int extractScheduleIntervalPeriod(IndexRequest indexRequest) {
        Map<String, Object> source = indexRequest.sourceAsMap();
        Map<String, Object> schedule = (Map<String, Object>) source.get("schedule");
        Map<String, Object> interval = (Map<String, Object>) schedule.get("interval");
        return ((Number) interval.get("period")).intValue();
    }

    public void testUpsertMemoryRetentionJob_NotGatedByLatch() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        // Even after the memoryRetentionJobStarted latch is set by a first upsert, subsequent upserts must still write.
        mlTaskManager.upsertMemoryRetentionJob(1);
        mlTaskManager.upsertMemoryRetentionJob(2);

        verify(client, times(2)).index(any(), any());
    }

    public void testUpsertMemoryRetentionJob_VersionConflictSwallowed() throws IOException {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener
                .onFailure(
                    new VersionConflictEngineException(new ShardId(ML_JOBS_INDEX, "_na_", 0), MLJobType.MEMORY_RETENTION.name(), "conflict")
                );
            return null;
        }).when(client).index(any(), any());

        // The swallow branch in indexJob treats a VersionConflictEngineException as success; no exception should escape.
        mlTaskManager.upsertMemoryRetentionJob(1);

        // Prove the swallow branch actually ran its success callback (not the error branch): the callback flips the
        // memoryRetentionJobStarted latch, so a subsequent CREATE-path call must early-return without a second index.
        // If the swallow logic were deleted/inverted, the latch would stay false and this CREATE would issue index #2.
        mlTaskManager.indexMemoryRetentionJob(24);

        verify(client, times(1)).index(any(), any());
    }

    public void testReconcileMemoryRetentionJob_UpsertsWhenIntervalDiffers() throws IOException {
        int persistedInterval = 24;
        int desiredInterval = 1;
        GetResponse getResponse = buildMemoryRetentionJobGetResponse(persistedInterval);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());
        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.reconcileMemoryRetentionJob(desiredInterval);

        ArgumentCaptor<IndexRequest> indexRequestCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client).index(indexRequestCaptor.capture(), any());
        assertEquals(DocWriteRequest.OpType.INDEX, indexRequestCaptor.getValue().opType());
    }

    public void testReconcileMemoryRetentionJob_NoOpWhenIntervalSame() throws IOException {
        int interval = 24;
        GetResponse getResponse = buildMemoryRetentionJobGetResponse(interval);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        mlTaskManager.reconcileMemoryRetentionJob(interval);

        verify(client, never()).index(any(), any());
    }

    public void testReconcileMemoryRetentionJob_NoOpWhenDocAbsent() throws IOException {
        GetResponse getResponse = mock(GetResponse.class);
        when(getResponse.isExists()).thenReturn(false);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        mlTaskManager.reconcileMemoryRetentionJob(1);

        verify(client, never()).index(any(), any());
    }

    private GetResponse buildMemoryRetentionJobGetResponse(int intervalHours) throws IOException {
        MLJobParameter jobParameter = new MLJobParameter(
            MLJobType.MEMORY_RETENTION.name(),
            new IntervalSchedule(Instant.now(), intervalHours, ChronoUnit.HOURS),
            120L,
            null,
            MLJobType.MEMORY_RETENTION,
            true
        );
        BytesReference bytesReference = BytesReference.bytes(jobParameter.toXContent(XContentFactory.jsonBuilder(), null));
        GetResult getResult = new GetResult(ML_JOBS_INDEX, MLJobType.MEMORY_RETENTION.name(), 1L, 1L, 1L, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }

    public void testUpdateMLTaskDirectly_NullTaskId() {
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        mlTaskManager.updateMLTaskDirectly(null, new HashMap<>(), listener);
        verify(listener).onFailure(any(IllegalArgumentException.class));
    }

    public void testUpdateMLTaskDirectly_InvalidStateType() {
        Map<String, Object> updatedFields = new HashMap<>();
        updatedFields.put("state", "INVALID_STATE");

        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        mlTaskManager.updateMLTaskDirectly("task_id", updatedFields, listener);
        verify(listener).onFailure(any(IllegalArgumentException.class));
    }

    public void testUpdateMLTaskDirectly_TaskDoneState() {
        Map<String, Object> updatedFields = new HashMap<>();
        updatedFields.put("state", MLTaskState.COMPLETED);

        doAnswer(invocation -> {
            ActionListener<UpdateResponse> actionListener = invocation.getArgument(1);
            UpdateRequest request = invocation.getArgument(0);
            // Verify retry policy is set for task done state
            assertEquals(3, request.retryOnConflict());

            ShardId shardId = new ShardId(new Index(ML_TASK_INDEX, "_na_"), 0);
            UpdateResponse response = new UpdateResponse(shardId, "task_id", 1, 1, 1, DocWriteResponse.Result.CREATED);
            actionListener.onResponse(response);
            return null;
        }).when(client).update(any(UpdateRequest.class), any());

        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        mlTaskManager.updateMLTaskDirectly("task_id", updatedFields, listener);
        verify(listener).onResponse(any(UpdateResponse.class));
    }

    public void testOnStaticMetricCollectionEnabledChanged() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(0);
            listener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initMLJobsIndex(any());

        doAnswer(invocation -> {
            ActionListener<IndexResponse> listener = invocation.getArgument(1);
            listener.onResponse(indexResponse);
            return null;
        }).when(client).index(any(), any());

        mlTaskManager.onStaticMetricCollectionEnabledChanged(true);
        verify(mlTaskManager).indexStatsCollectorJob(true);

        mlTaskManager.onStaticMetricCollectionEnabledChanged(false);
        verify(mlTaskManager).indexStatsCollectorJob(false);
    }

    public void testTaskRemovedListener_calledOnceWithRemovedTask() {
        java.util.List<MLTask> removed = new java.util.ArrayList<>();
        mlTaskManager.addTaskRemovedListener(removed::add);
        mlTaskManager.add(mlTask);

        mlTaskManager.remove(mlTask.getTaskId());
        mlTaskManager.remove(mlTask.getTaskId());
        mlTaskManager.remove("unknown");

        assertEquals(1, removed.size());
        assertSame(mlTask, removed.get(0));
    }

    public void testTaskRemovedListener_failureDoesNotPreventRemovalOrOtherListeners() {
        java.util.List<MLTask> removed = new java.util.ArrayList<>();
        mlTaskManager.addTaskRemovedListener(task -> { throw new RuntimeException("listener bug"); });
        mlTaskManager.addTaskRemovedListener(removed::add);
        mlTaskManager.add(mlTask);

        mlTaskManager.remove(mlTask.getTaskId());

        assertFalse(mlTaskManager.contains(mlTask.getTaskId()));
        assertEquals(1, removed.size());
    }

    public void testTaskRemovedListener_calledWhenTaskCompletesThroughUpdate() {
        java.util.List<MLTask> removed = new java.util.ArrayList<>();
        mlTaskManager.addTaskRemovedListener(removed::add);
        mlTaskManager.add(mlTask);

        mlTaskManager.updateMLTask(mlTask.getTaskId(), null, java.util.Map.of(MLTask.STATE_FIELD, MLTaskState.COMPLETED), 0, true);

        assertEquals(1, removed.size());
    }
}
