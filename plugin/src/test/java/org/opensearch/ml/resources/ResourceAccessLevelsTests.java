/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.resources;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.xcontent.DeprecationHandler;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.ml.common.transport.controller.MLControllerDeleteAction;
import org.opensearch.ml.common.transport.controller.MLControllerGetAction;
import org.opensearch.ml.common.transport.controller.MLCreateControllerAction;
import org.opensearch.ml.common.transport.controller.MLUpdateControllerAction;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskAction;
import org.opensearch.ml.common.transport.task.MLCancelBatchJobAction;
import org.opensearch.ml.common.transport.task.MLTaskGetAction;
import org.opensearch.ml.common.transport.upload_chunk.MLUploadModelChunkAction;

public class ResourceAccessLevelsTests {

    @SuppressWarnings("unchecked")
    private static List<String> allowedActions(String resourceType, String accessLevel) throws IOException {
        try (
            InputStream in = ResourceAccessLevelsTests.class.getClassLoader().getResourceAsStream("resource-access-levels.yml");
            XContentParser parser = XContentType.YAML
                .xContent()
                .createParser(NamedXContentRegistry.EMPTY, DeprecationHandler.THROW_UNSUPPORTED_OPERATION, in)
        ) {
            Map<String, Object> types = (Map<String, Object>) parser.map().get("resource_types");
            Map<String, Object> levels = (Map<String, Object>) types.get(resourceType);
            return (List<String>) ((Map<String, Object>) levels.get(accessLevel)).get("allowed_actions");
        }
    }

    /** A sharee who may start a batch predict must also be able to read the status of that job. */
    @Test
    public void modelReadLevelsCanPollTheTasksTheyCanStart() throws IOException {
        for (String level : List.of("ml_read_only", "ml_read_write")) {
            List<String> actions = allowedActions("ml-model", level);
            assertThat(level, actions, hasItem(MLPredictionTaskAction.NAME));
            assertThat(level, actions, hasItem(MLTaskGetAction.NAME));
        }
    }

    /** A controller and the chunks of a model have no access control of their own, so the model's level covers them. */
    @Test
    public void onlyWritableModelLevelsCanManageControllersAndUploadChunks() throws IOException {
        List<String> writeActions = List
            .of(
                MLUploadModelChunkAction.NAME,
                MLCreateControllerAction.NAME,
                MLControllerGetAction.NAME,
                MLUpdateControllerAction.NAME,
                MLControllerDeleteAction.NAME
            );
        assertThat(allowedActions("ml-model", "ml_read_write"), hasItems(writeActions.toArray(String[]::new)));
        for (String action : writeActions) {
            assertThat(action, allowedActions("ml-model", "ml_read_only"), not(hasItem(action)));
        }
    }

    @Test
    public void onlyWritableModelLevelsCanCancelABatchJob() throws IOException {
        assertThat(allowedActions("ml-model", "ml_read_write"), hasItem(MLCancelBatchJobAction.NAME));
        assertThat(allowedActions("ml-model", "ml_read_only"), not(hasItem(MLCancelBatchJobAction.NAME)));
    }
}
