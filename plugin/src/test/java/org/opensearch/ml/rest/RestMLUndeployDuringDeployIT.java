/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import static org.opensearch.ml.common.MLTask.MODEL_ID_FIELD;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Before;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.common.transport.model_group.MLRegisterModelGroupInput;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUndeployDuringDeployIT extends MLCommonsRestTestCase {

    private static final int MAX_ATTEMPTS = 8;
    private static final long UNDEPLOY_DELAY_STEP_MS = 250;

    private MLRegisterModelInput registerModelInput;

    @Before
    public void setup() throws IOException {
        MLRegisterModelGroupInput modelGroupInput = MLRegisterModelGroupInput.builder().name("undeploy_during_deploy_group").build();
        AtomicReference<String> modelGroupId = new AtomicReference<>();
        registerModelGroup(
            client(),
            TestHelper.toJsonString(modelGroupInput),
            result -> modelGroupId.set((String) result.get("model_group_id"))
        );
        registerModelInput = createRegisterModelInput(modelGroupId.get());
    }

    /**
     * An undeploy that lands while the model is deploying cancels the deploy, which then fails on every node. The model
     * must end UNDEPLOYED, not DEPLOY_FAILED. The undeploy has to land while the deploy runs, so the cycle is repeated, with
     * the undeploy sent a little later each time, until a deploy fails that way.
     */
    public void testUndeployDuringDeployLeavesModelUndeployed() throws Exception {
        String registerTaskId = registerModel(TestHelper.toJsonString(registerModelInput));
        waitForTask(registerTaskId, MLTaskState.COMPLETED);
        AtomicReference<String> modelId = new AtomicReference<>();
        getTask(client(), registerTaskId, task -> modelId.set((String) task.get(MODEL_ID_FIELD)));

        boolean deployCancelled = false;
        for (int attempt = 0; attempt < MAX_ATTEMPTS && !deployCancelled; attempt++) {
            String deployTaskId = deployModel(modelId.get());
            // vary when the undeploy lands, so one attempt hits the deploy while its cache entry exists
            Thread.sleep(attempt * UNDEPLOY_DELAY_STEP_MS);
            undeployModel(modelId.get());
            waitUntil(() -> {
                try {
                    String state = getTaskState(deployTaskId);
                    return !MLTaskState.CREATED.name().equals(state) && !MLTaskState.RUNNING.name().equals(state);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }, 60, TimeUnit.SECONDS);
            deployCancelled = MLTaskState.FAILED.name().equals(getTaskState(deployTaskId));
            if (deployCancelled) {
                // the failed deploy's result is written right after the task fails; give it time to land
                Thread.sleep(3000);
                assertEquals("UNDEPLOYED", modelState(modelId.get()));
            } else {
                // the undeploy landed before or after the deploy ran; reset and retry
                undeployModel(modelId.get());
            }
        }
        assertTrue("No deploy was cancelled by the undeploy in " + MAX_ATTEMPTS + " attempts", deployCancelled);
    }

    private String modelState(String modelId) throws IOException {
        AtomicReference<String> state = new AtomicReference<>();
        getModel(client(), modelId, (Map<String, Object> model) -> state.set((String) model.get("model_state")));
        return state.get();
    }
}
