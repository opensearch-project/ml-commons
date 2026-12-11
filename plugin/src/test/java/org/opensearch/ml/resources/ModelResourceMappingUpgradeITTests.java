/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.resources;

import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_SYNC_UP_JOB_INTERVAL_IN_SECONDS;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Before;
import org.opensearch.action.admin.indices.create.CreateIndexRequest;
import org.opensearch.action.support.PlainActionFuture;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.ml.action.MLCommonsIntegTestCase;
import org.opensearch.ml.common.MLIndex;
import org.opensearch.ml.common.utils.IndexUtils;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.test.OpenSearchIntegTestCase;

/**
 * A model index created before models were resources gets the resource-sharing fields as keywords, because the
 * resource-sharing filter matches them with exact terms.
 */
@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.TEST, numDataNodes = 1)
public class ModelResourceMappingUpgradeITTests extends MLCommonsIntegTestCase {

    // The last model index schema without resource_type and all_shared_principals
    private static final int SCHEMA_VERSION_WITHOUT_RESOURCE_FIELDS = 15;

    @Override
    protected Settings nodeSettings(int ordinal) {
        return Settings.builder().put(super.nodeSettings(ordinal)).put(ML_COMMONS_SYNC_UP_JOB_INTERVAL_IN_SECONDS.getKey(), 0).build();
    }

    @Before
    @SuppressWarnings("unchecked")
    public void resetMappingFlag() throws Exception {
        Field field = MLIndicesHandler.class.getDeclaredField("indexMappingUpdated");
        field.setAccessible(true);
        ((Map<String, AtomicBoolean>) field.get(null)).get(ML_MODEL_INDEX).set(false);
    }

    @SuppressWarnings("unchecked")
    public void testInitializingAnOlderModelIndexMapsTheResourceFieldsAsKeywords() throws IOException {
        Map<String, Object> previous = XContentHelper.convertToMap(XContentType.JSON.xContent(), MLIndex.MODEL.getMapping(), true);
        int currentVersion = (Integer) ((Map<String, Object>) previous.get("_meta")).get("schema_version");
        ((Map<String, Object>) previous.get("_meta")).put("schema_version", SCHEMA_VERSION_WITHOUT_RESOURCE_FIELDS);
        Map<String, Object> previousProperties = (Map<String, Object>) previous.get("properties");
        assertNotNull(previousProperties.remove("resource_type"));
        assertNotNull(previousProperties.remove("all_shared_principals"));
        XContentBuilder builder = XContentBuilder.builder(XContentType.JSON.xContent()).map(previous);
        client()
            .admin()
            .indices()
            .create(
                new CreateIndexRequest(ML_MODEL_INDEX)
                    .mapping(builder.toString(), XContentType.JSON)
                    .settings(IndexUtils.DEFAULT_INDEX_SETTINGS)
            )
            .actionGet();

        PlainActionFuture<Boolean> initialized = PlainActionFuture.newFuture();
        internalCluster().getInstance(MLIndicesHandler.class).initModelIndexIfAbsent(initialized);
        assertTrue(initialized.actionGet());

        Map<String, Object> mapping = client()
            .admin()
            .indices()
            .prepareGetMappings(ML_MODEL_INDEX)
            .get()
            .getMappings()
            .get(ML_MODEL_INDEX)
            .getSourceAsMap();
        Map<String, Object> properties = (Map<String, Object>) mapping.get("properties");
        assertEquals(currentVersion, ((Map<String, Object>) mapping.get("_meta")).get("schema_version"));
        assertNotNull("resource_type is not mapped", properties.get("resource_type"));
        assertEquals("keyword", ((Map<String, Object>) properties.get("resource_type")).get("type"));
        assertEquals("keyword", ((Map<String, Object>) properties.get("all_shared_principals")).get("type"));
    }
}
