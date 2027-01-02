/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.util.Map;

import org.opensearch.client.Response;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.utils.TestHelper;

public class RestMLFailedRegisterModelGroupVersionIT extends MLCommonsRestTestCase {

    private static final String MODEL_CONFIG = "{\"model_type\": \"bert\", \"embedding_dimension\": 384, "
        + "\"framework_type\": \"sentence_transformers\"}";
    private static final String HASH = "e13b74006290a9d0f58c1376f9629d4ebc05a0f9385f40db837452b167ae9021";

    /**
     * A registration that fails before its model document is written must hand its model group version back, so the next
     * registration in the group gets that version instead of skipping it.
     */
    public void testRegistrationThatFailsBeforeTheModelDocIsWrittenKeepsTheGroupVersion() throws Exception {
        String takenModelId = "taken-model-id-" + randomAlphaOfLength(8).toLowerCase();
        Response metaResponse = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/models/meta",
                null,
                "{\"name\": \"taken-"
                    + takenModelId
                    + "\", \"model_id\": \""
                    + takenModelId
                    + "\", \"function_name\": \"TEXT_EMBEDDING\", \"model_format\": \"TORCH_SCRIPT\", "
                    + "\"model_content_size_in_bytes\": 1000, \"model_content_hash_value\": \""
                    + HASH
                    + "\", \"total_chunks\": 2, \"model_config\": "
                    + MODEL_CONFIG
                    + "}",
                null
            );
        assertEquals(takenModelId, parseResponseToMap(metaResponse).get("model_id"));

        Response groupResponse = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/model_groups/_register",
                null,
                "{\"name\": \"version-group-" + takenModelId + "\"}",
                null
            );
        String modelGroupId = (String) parseResponseToMap(groupResponse).get("model_group_id");
        assertEquals(0, latestVersion(modelGroupId));

        // The model id is taken, so writing the model document fails.
        Response registerResponse = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/models/_register",
                null,
                "{\"name\": \"url-model\", \"version\": \"1.0.0\", \"model_group_id\": \""
                    + modelGroupId
                    + "\", \"model_id\": \""
                    + takenModelId
                    + "\", \"function_name\": \"TEXT_EMBEDDING\", \"model_format\": \"TORCH_SCRIPT\", "
                    + "\"model_content_hash_value\": \""
                    + HASH
                    + "\", \"url\": \"https://example.com/model.zip\", \"model_config\": "
                    + MODEL_CONFIG
                    + "}",
                null
            );
        String taskId = (String) parseResponseToMap(registerResponse).get("task_id");
        waitForTask(taskId, MLTaskState.FAILED);

        assertBusy(() -> assertEquals(0, latestVersion(modelGroupId)));
    }

    private int latestVersion(String modelGroupId) throws Exception {
        Response response = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/model_groups/" + modelGroupId, null, "", null);
        Map<String, Object> group = parseResponseToMap(response);
        return ((Number) group.get("latest_version")).intValue();
    }
}
