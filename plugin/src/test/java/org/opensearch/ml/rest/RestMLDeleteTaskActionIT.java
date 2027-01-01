/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Rule;
import org.junit.rules.ExpectedException;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.utils.TestHelper;

public class RestMLDeleteTaskActionIT extends MLCommonsRestTestCase {

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    public void testDeleteTaskAPI_Success() throws IOException, InterruptedException {
        trainAsyncWithSample(trainResult -> {
            assertFalse(trainResult.containsKey("model_id"));
            String taskId = (String) trainResult.get("task_id");
            assertNotNull(taskId);
            String status = (String) trainResult.get("status");
            assertEquals(MLTaskState.CREATED.name(), status);
            try {
                deleteTask(client(), taskId, deleteModelResponse -> {
                    String deleted = (String) deleteModelResponse.get("result");
                    assertEquals(deleted, "deleted");
                });
            } catch (IOException e) {
                assertNull(e);
            }
        }, true);
    }

    public void testDeleteRunningTask_ReturnsBadRequest() throws IOException, InterruptedException {
        AtomicReference<String> taskId = new AtomicReference<>();
        trainAsyncWithSample(trainResult -> taskId.set((String) trainResult.get("task_id")), true);
        assertNotNull(taskId.get());
        waitForTask(taskId.get(), MLTaskState.COMPLETED);
        // Put the task back in RUNNING, as a task is while its work is in progress.
        TestHelper
            .makeRequest(
                adminClient(),
                "POST",
                "/.plugins-ml-task/_update/" + taskId.get() + "?refresh=true",
                null,
                "{\"doc\": {\"state\": \"RUNNING\"}}",
                null
            );

        ResponseException e = expectThrows(ResponseException.class, () -> deleteTask(client(), taskId.get(), r -> {}));

        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(TestHelper.httpEntityToString(e.getResponse().getEntity()).contains("Task cannot be deleted in running state"));
        getTask(client(), taskId.get(), task -> assertEquals(MLTaskState.RUNNING.name(), task.get("state")));
    }
}
