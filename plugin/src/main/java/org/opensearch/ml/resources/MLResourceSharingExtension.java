/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.resources;

import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_RESOURCE_TYPE;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_RESOURCE_TYPE;
import static org.opensearch.ml.common.CommonValue.RESOURCE_TYPE_FIELD;
import static org.opensearch.ml.common.MLModel.MODEL_ID_FIELD;
import static org.opensearch.ml.common.MLModel.MODEL_STATE_FIELD;

import java.util.Set;
import java.util.function.Function;

import org.opensearch.ml.common.ResourceSharingClientAccessor;
import org.opensearch.security.spi.resources.ResourceProvider;
import org.opensearch.security.spi.resources.ResourceSharingExtension;
import org.opensearch.security.spi.resources.client.ResourceSharingClient;

public class MLResourceSharingExtension implements ResourceSharingExtension {

    /**
     * Models are the shareable unit now, so sharing a model group is superseded. The registration stays so existing
     * group shares keep working, and so the migration can derive each model's owner and recipients from its group's
     * sharing record; its removal is gated on a shipped migration path (ml-commons issue 5107).
     */
    private static final ResourceProvider MODEL_GROUP_PROVIDER = new ResourceProvider() {

        @Override
        public String resourceType() {
            return ML_MODEL_GROUP_RESOURCE_TYPE;
        }

        @Override
        public String resourceIndexName() {
            return ML_MODEL_GROUP_INDEX;
        }
    };

    /**
     * Models are shareable in their own right. A model has no parent: its own sharing record is the only authority, so
     * a share of its model group grants nothing on the model.
     */
    private static final ResourceProvider MODEL_PROVIDER = new ResourceProvider() {

        @Override
        public String resourceType() {
            return ML_MODEL_RESOURCE_TYPE;
        }

        @Override
        public String resourceIndexName() {
            return ML_MODEL_INDEX;
        }

        /**
         * Model chunks share {@link org.opensearch.ml.common.CommonValue#ML_MODEL_INDEX} with model metadata
         * documents and are not resources. Only metadata documents carry {@code resource_type}, so a chunk write
         * resolves to no provider and is skipped. The framework returns the extracted field value as the resource
         * type, so the stamped value has to be the type identifier itself, not a discriminator of our choosing.
         */
        @Override
        public String typeField() {
            return RESOURCE_TYPE_FIELD;
        }

        /**
         * Matches a metadata document by its {@code resource_type}. A document written before {@code resource_type}
         * existed matches by its {@code model_state}, or, if it was written before 2.4, by the absence of
         * {@code model_id}, which every chunk carries. Both are keyword fields; the index listener cannot read a numeric
         * field such as {@code chunk_number}.
         */
        @Override
        public boolean matchesResource(Function<String, String> fieldValue) {
            String type = fieldValue.apply(RESOURCE_TYPE_FIELD);
            if (type != null) {
                return ML_MODEL_RESOURCE_TYPE.equals(type);
            }
            return fieldValue.apply(MODEL_STATE_FIELD) != null || fieldValue.apply(MODEL_ID_FIELD) == null;
        }

        /**
         * Migration attribution reads the owner from the document. {@code MLModel} declares a {@code user} field and
         * the index maps it, but registration does not populate it yet, so migration takes the owner from the model's
         * group (see {@code docs/model_access_control.md}).
         */
        @Override
        public String ownerNamePath() {
            return "/user/name";
        }

        @Override
        public String ownerBackendRolesPath() {
            return "/user/backend_roles";
        }

        /** The model index maps no workspaces field, so opt out rather than have the write path look for one. */
        @Override
        public String workspacesField() {
            return null;
        }
    };

    @Override
    public Set<ResourceProvider> getResourceProviders() {
        return Set.of(MODEL_GROUP_PROVIDER, MODEL_PROVIDER);
    }

    @Override
    public void assignResourceSharingClient(ResourceSharingClient resourceSharingClient) {
        ResourceSharingClientAccessor.getInstance().setResourceSharingClient(resourceSharingClient);
    }
}
