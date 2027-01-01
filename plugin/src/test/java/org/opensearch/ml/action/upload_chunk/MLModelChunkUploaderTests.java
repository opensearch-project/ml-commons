/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.upload_chunk;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.commons.ConfigConstants;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.get.GetResult;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.transport.upload_chunk.MLUploadModelChunkInput;
import org.opensearch.ml.common.transport.upload_chunk.MLUploadModelChunkResponse;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

public class MLModelChunkUploaderTests extends OpenSearchTestCase {

    public static final String USER_STRING = "myuser|role1,role2|myTenant";
    private String indexName = "testIndex";

    @Mock
    private MLIndicesHandler mlIndicesHandler;

    @Mock
    private ThreadPool threadPool;

    @Mock
    private Client client;

    @Mock
    private ActionListener<MLUploadModelChunkResponse> actionListener;

    private ThreadContext threadContext;

    private MLModelChunkUploader mlModelChunkUploader;

    @Mock
    private ExecutorService executorService;

    @Mock
    private IndexResponse indexResponse;

    @Mock
    private NamedXContentRegistry xContentRegistry;

    @Mock
    private ModelAccessControlHelper modelAccessControlHelper;

    @Before
    public void setup() throws IOException {
        MockitoAnnotations.openMocks(this);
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

        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(5);
            listener.onResponse(true);
            return null;
        }).when(modelAccessControlHelper).validateModelAccess(any(), any(), any(), any(), any(), any());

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
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onResponse(mock(UpdateResponse.class));
            return null;
        }).when(client).update(any(), any());

        doAnswer(invocation -> {
            ActionListener<Boolean> actionListener = invocation.getArgument(0);
            actionListener.onResponse(true);
            return null;
        }).when(mlIndicesHandler).initModelIndexIfAbsent(any());

        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, "alex|IT,HR|engineering,operations");

        mlModelChunkUploader = new MLModelChunkUploader(mlIndicesHandler, client, xContentRegistry, modelAccessControlHelper);

        MLModel mlModel = MLModel
            .builder()
            .user(User.parse(USER_STRING))
            .version("111")
            .name("Test Model")
            .modelId("someModelId")
            .algorithm(FunctionName.BATCH_RCF)
            .content("content")
            .totalChunks(2)
            .build();
        XContentBuilder content = mlModel.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult(indexName, "111", 111l, 111l, 111l, true, bytesReference, null, null);
        final GetResponse getResponse = new GetResponse(getResult);
        doAnswer(invocation -> {
            ActionListener<GetResponse> actionListener = invocation.getArgument(1);
            actionListener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());
    }

    public void testConstructor() {
        assertNotNull(mlModelChunkUploader);
    }

    public void testUploadModelChunk() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<MLUploadModelChunkResponse> argumentCaptor = ArgumentCaptor.forClass(MLUploadModelChunkResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
    }

    public void test_NoResponseInitModelIndex() {
        doAnswer(invocation -> {
            ActionListener<Boolean> actionListener = invocation.getArgument(0);
            actionListener.onResponse(false);
            return null;
        }).when(mlIndicesHandler).initModelIndexIfAbsent(any());

        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("No response to create ML Model index", argumentCaptor.getValue().getMessage());
    }

    private MLUploadModelChunkInput prepareRequest() {
        final byte[] content = new byte[] { 1, 2, 3, 4 };
        MLUploadModelChunkInput input = MLUploadModelChunkInput.builder().chunkNumber(0).modelId("someModelId").content(content).build();
        return input;
    }

    public void testUploadModelChunkNumberEqualsChunkCount() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(1);
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<MLUploadModelChunkResponse> argumentCaptor = ArgumentCaptor.forClass(MLUploadModelChunkResponse.class);
        verify(actionListener).onResponse(argumentCaptor.capture());
    }

    public void testUploadLastChunk_UpdatesModelStateWithoutReindexingMetaDoc() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(1);
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);

        // only the chunk document is indexed; the meta document gets a partial update
        ArgumentCaptor<IndexRequest> indexCaptor = ArgumentCaptor.forClass(IndexRequest.class);
        verify(client, times(1)).index(indexCaptor.capture(), any());
        assertEquals("someModelId_1", indexCaptor.getValue().id());

        ArgumentCaptor<UpdateRequest> updateCaptor = ArgumentCaptor.forClass(UpdateRequest.class);
        verify(client).update(updateCaptor.capture(), any());
        UpdateRequest updateRequest = updateCaptor.getValue();
        assertEquals("someModelId", updateRequest.id());
        Map<String, Object> doc = updateRequest.doc().sourceAsMap();
        assertEquals(Set.of(MLModel.MODEL_STATE_FIELD, MLModel.LAST_UPDATED_TIME_FIELD), doc.keySet());
        assertEquals(MLModelState.REGISTERED.name(), doc.get(MLModel.MODEL_STATE_FIELD));
        assertEquals(3, updateRequest.retryOnConflict());
        verify(actionListener).onResponse(any(MLUploadModelChunkResponse.class));
    }

    public void testUploadLastChunk_ModelStateUpdateFailureFailsTheRequest() {
        RuntimeException updateFailure = new RuntimeException("update failure");
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(1);
            listener.onFailure(updateFailure);
            return null;
        }).when(client).update(any(), any());
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(1);

        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);

        // the model never became REGISTERED, so the caller must not be told the upload is done
        verify(actionListener).onFailure(updateFailure);
        verify(actionListener, never()).onResponse(any());
    }

    public void testUploadIntermediateChunk_DoesNotTouchModelState() {
        mlModelChunkUploader.uploadModelChunk(prepareRequest(), actionListener);

        verify(client, never()).update(any(), any());
        verify(actionListener).onResponse(any(MLUploadModelChunkResponse.class));
    }

    public void testDoExecute_userHasNoAccessException() {
        doAnswer(invocation -> {
            ActionListener<Boolean> listener = invocation.getArgument(5);
            listener.onResponse(false);
            return null;
        }).when(modelAccessControlHelper).validateModelAccess(any(), any(), any(), any(), any(), any());

        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(1);
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("You don't have permissions to perform this operation on this model.", argumentCaptor.getValue().getMessage());
        assertTrue(argumentCaptor.getValue() instanceof OpenSearchStatusException);
        assertEquals(RestStatus.FORBIDDEN, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
    }

    public void test_ExceptionFailedToIndexModelGroup() {
        doAnswer(invocation -> {
            ActionListener<IndexResponse> actionListener = invocation.getArgument(1);
            actionListener.onFailure(new Exception("Index Not Found"));
            return null;
        }).when(client).index(any(), any());

        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(1);
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Index Not Found", argumentCaptor.getValue().getMessage());
    }

    public void testUploadModelChunkWithNullContent() {
        final byte[] content = new byte[] {};
        MLUploadModelChunkInput uploadModelChunkInput = MLUploadModelChunkInput
            .builder()
            .chunkNumber(0)
            .modelId("someModelId")
            .content(content)
            .build();
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Chunk size either 0 or null", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
    }

    public void testUploadModelChunkNumberGreaterThanTotalCount() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(5);
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Chunk number exceeds total chunks", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
    }

    public void testUploadModelChunkNegativeNumber() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(-1);
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Chunk number must not be negative", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
        verify(client, never()).index(any(), any());
    }

    public void testUploadModelChunkSizeMorethan10MB() {
        byte[] content = new byte[] { 1, 2, 3, 4 };
        MLModelChunkUploader spy = Mockito.spy(mlModelChunkUploader);
        when(spy.validateChunkSize(content.length)).thenReturn(true);
        MLUploadModelChunkInput input = MLUploadModelChunkInput.builder().chunkNumber(0).modelId("someModelId").content(content).build();
        spy.uploadModelChunk(input, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Chunk size exceeds 10MB", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.BAD_REQUEST, ((OpenSearchStatusException) argumentCaptor.getValue()).status());
    }

    public void testUploadModelChunkModelNotFound() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(5);
        doAnswer(invocation -> {
            ActionListener<GetResponse> actionListener = invocation.getArgument(1);
            actionListener.onResponse(null);
            return null;
        }).when(client).get(any(), any());
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to find model", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.NOT_FOUND, argumentCaptor.getValue().status());
    }

    public void testUploadModelChunkModelIndexNotFound() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(5);
        doAnswer(invocation -> {
            ActionListener<GetResponse> actionListener = invocation.getArgument(1);
            actionListener.onFailure(new IndexNotFoundException("Index Not Found"));
            return null;
        }).when(client).get(any(), any());
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to find model", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.NOT_FOUND, argumentCaptor.getValue().status());
    }

    public void testUploadModelChunkIndexNotFound() {
        MLUploadModelChunkInput uploadModelChunkInput = prepareRequest();
        uploadModelChunkInput.setChunkNumber(5);
        doAnswer(invocation -> {
            ActionListener<GetResponse> actionListener = invocation.getArgument(1);
            actionListener.onFailure(new Exception("Index Not Found"));
            return null;
        }).when(client).get(any(), any());
        mlModelChunkUploader.uploadModelChunk(uploadModelChunkInput, actionListener);
        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(argumentCaptor.capture());
        assertEquals("Index Not Found", argumentCaptor.getValue().getMessage());
    }

    public void testExceeds10MB() {
        final boolean exceeds = mlModelChunkUploader.validateChunkSize(999999999);
        assertTrue(exceeds);
    }
}
