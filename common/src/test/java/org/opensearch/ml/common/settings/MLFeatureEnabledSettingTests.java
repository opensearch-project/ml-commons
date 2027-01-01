/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Iterator;
import java.util.List;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.ml.common.connector.auth.AuthTestFixtures;
import org.opensearch.ml.common.connector.auth.TokenEndpointAllowlist;

public class MLFeatureEnabledSettingTests {

    private ClusterService mockClusterService;
    private ClusterSettings mockClusterSettings;

    @Before
    public void setUp() {
        mockClusterService = mock(ClusterService.class);
        // Create a real ClusterSettings instance with an empty set of registered settings
        mockClusterSettings = new ClusterSettings(
            Settings.EMPTY,
            Set
                .of(
                    MLCommonsSettings.ML_COMMONS_REMOTE_INFERENCE_ENABLED,
                    MLCommonsSettings.ML_COMMONS_AGENT_FRAMEWORK_ENABLED,
                    MLCommonsSettings.ML_COMMONS_UNIFIED_AGENT_API_ENABLED,
                    MLCommonsSettings.ML_COMMONS_AGENTIC_SEARCH_TEMPLATE_ENABLED,
                    MLCommonsSettings.ML_COMMONS_LOCAL_MODEL_ENABLED,
                    MLCommonsSettings.ML_COMMONS_CONNECTOR_PRIVATE_IP_ENABLED,
                    MLCommonsSettings.ML_COMMONS_CONTROLLER_ENABLED,
                    MLCommonsSettings.ML_COMMONS_OFFLINE_BATCH_INGESTION_ENABLED,
                    MLCommonsSettings.ML_COMMONS_OFFLINE_BATCH_INFERENCE_ENABLED,
                    MLCommonsSettings.ML_COMMONS_MULTI_TENANCY_ENABLED,
                    MLCommonsSettings.ML_COMMONS_MCP_SERVER_ENABLED,
                    MLCommonsSettings.ML_COMMONS_RAG_PIPELINE_FEATURE_ENABLED,
                    MLCommonsSettings.ML_COMMONS_METRIC_COLLECTION_ENABLED,
                    MLCommonsSettings.ML_COMMONS_STATIC_METRIC_COLLECTION_ENABLED,
                    MLCommonsSettings.ML_COMMONS_EXECUTE_TOOL_ENABLED,
                    MLCommonsSettings.ML_COMMONS_MCP_CONNECTOR_ENABLED,
                    MLCommonsSettings.ML_COMMONS_AGENTIC_MEMORY_ENABLED,
                    MLCommonsSettings.ML_COMMONS_REMOTE_AGENTIC_MEMORY_ENABLED,
                    MLCommonsSettings.ML_COMMONS_MEMORY_RETENTION_ENABLED,
                    MLCommonsSettings.ML_COMMONS_VERTEXAI_CONNECTOR_ENABLED,
                    MLCommonsSettings.ML_COMMONS_VERTEXAI_ADC_ENABLED,
                    MLCommonsSettings.ML_COMMONS_MUTUAL_TLS_ENABLED,
                    MLCommonsSettings.ML_COMMONS_INDEX_INSIGHT_FEATURE_ENABLED,
                    MLCommonsSettings.ML_COMMONS_STREAM_ENABLED,
                    MLCommonsSettings.ML_COMMONS_MAX_JSON_SIZE,
                    MLCommonsSettings.ML_COMMONS_MCP_HEADER_PASSTHROUGH_ENABLED,
                    MLCommonsSettings.ML_COMMONS_AG_UI_ENABLED,
                    MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX,
                    MLCommonsSettings.ML_COMMONS_CONNECTOR_AUTH_ENABLED,
                    MLCommonsSettings.ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX,
                    MLCommonsSettings.ML_COMMONS_OAUTH2_TOKEN_CACHE_MAX_SECONDS,
                    MLCommonsSettings.ML_COMMONS_CONNECTOR_OAUTH2_EXTENSION_GRANTS,
                    MLCommonsSettings.ML_COMMONS_CONNECTOR_LEGACY_ACTION_URL_ORIGIN_ENABLED
                )
        );
        when(mockClusterService.getClusterSettings()).thenReturn(mockClusterSettings);
    }

    @Test
    public void testDefaults_allFeaturesEnabled() {
        Settings settings = Settings
            .builder()
            .put("plugins.ml_commons.remote_inference.enabled", true)
            .put("plugins.ml_commons.agent_framework_enabled", true)
            .put("plugins.ml_commons.local_model.enabled", true)
            .put("plugins.ml_commons.connector.private_ip_enabled", true)
            .put("plugins.ml_commons.controller_enabled", true)
            .put("plugins.ml_commons.offline_batch_ingestion_enabled", true)
            .put("plugins.ml_commons.offline_batch_inference_enabled", true)
            .put("plugins.ml_commons.multi_tenancy_enabled", true)
            .put("plugins.ml_commons.mcp_server_enabled", true)
            .put("plugins.ml_commons.rag_pipeline_feature_enabled", true)
            .put("plugins.ml_commons.metrics_collection_enabled", true)
            .put("plugins.ml_commons.metrics_static_collection_enabled", true)
            .put("plugins.ml_commons.mcp_connector_enabled", true)
            .put("plugins.ml_commons.agentic_search_enabled", true)
            .put("plugins.ml_commons.agentic_memory_enabled", true)
            .put("plugins.ml_commons.remote_agentic_memory_enabled", true)
            .put("plugins.ml_commons.stream_enabled", true)
            .put("plugins.ml_commons.unified_agent_api_enabled", true)
            .build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertTrue(setting.isRemoteInferenceEnabled());
        assertTrue(setting.isAgentFrameworkEnabled());
        // Local models are never enabled together with multi-tenancy.
        assertFalse(setting.isLocalModelEnabled());
        assertTrue(setting.isConnectorPrivateIpEnabled());
        assertTrue(setting.isControllerEnabled());
        assertTrue(setting.isOfflineBatchIngestionEnabled());
        assertTrue(setting.isOfflineBatchInferenceEnabled());
        assertTrue(setting.isMultiTenancyEnabled());
        assertTrue(setting.isMcpServerEnabled());
        assertTrue(setting.isRagSearchPipelineEnabled());
        assertTrue(setting.isMetricCollectionEnabled());
        assertTrue(setting.isStaticMetricCollectionEnabled());
        assertTrue(setting.isMcpConnectorEnabled());
        assertTrue(setting.isAgenticMemoryEnabled());
        assertTrue(setting.isRemoteAgenticMemoryEnabled());
        assertTrue(setting.isStreamEnabled());
        assertTrue(setting.isUnifiedAgentApiEnabled());
    }

    @Test
    public void testDefaults_someFeaturesDisabled() {
        Settings settings = Settings
            .builder()
            .put("plugins.ml_commons.remote_inference.enabled", false)
            .put("plugins.ml_commons.agent_framework_enabled", false)
            .put("plugins.ml_commons.local_model.enabled", false)
            .put("plugins.ml_commons.connector.private_ip_enabled", false)
            .put("plugins.ml_commons.controller_enabled", false)
            .put("plugins.ml_commons.offline_batch_ingestion_enabled", false)
            .put("plugins.ml_commons.offline_batch_inference_enabled", false)
            .put("plugins.ml_commons.multi_tenancy_enabled", false)
            .put("plugins.ml_commons.mcp_server_enabled", false)
            .put("plugins.ml_commons.rag_pipeline_feature_enabled", false)
            .put("plugins.ml_commons.metrics_collection_enabled", false)
            .put("plugins.ml_commons.metrics_static_collection_enabled", false)
            .put("plugins.ml_commons.mcp_connector_enabled", false)
            .put("plugins.ml_commons.agentic_search_enabled", false)
            .put("plugins.ml_commons.agentic_memory_enabled", false)
            .put("plugins.ml_commons.remote_agentic_memory_enabled", false)
            .put("plugins.ml_commons.stream_enabled", false)
            .put("plugins.ml_commons.unified_agent_api_enabled", false)
            .build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertFalse(setting.isRemoteInferenceEnabled());
        assertFalse(setting.isAgentFrameworkEnabled());
        assertFalse(setting.isLocalModelEnabled());
        assertFalse(setting.isConnectorPrivateIpEnabled());
        assertFalse(setting.isControllerEnabled());
        assertFalse(setting.isOfflineBatchIngestionEnabled());
        assertFalse(setting.isOfflineBatchInferenceEnabled());
        assertFalse(setting.isMultiTenancyEnabled());
        assertFalse(setting.isMcpServerEnabled());
        assertFalse(setting.isRagSearchPipelineEnabled());
        assertFalse(setting.isMetricCollectionEnabled());
        assertFalse(setting.isStaticMetricCollectionEnabled());
        assertFalse(setting.isMcpConnectorEnabled());
        assertFalse(setting.isAgenticMemoryEnabled());
        assertFalse(setting.isRemoteAgenticMemoryEnabled());
        assertFalse(setting.isStreamEnabled());
        assertFalse(setting.isUnifiedAgentApiEnabled());
    }

    @Test
    public void testMultiTenancyChangeNotifiesListeners() {
        Settings settings = Settings.builder().put("plugins.ml_commons.multi_tenancy_enabled", false).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        SettingsChangeListener mockListener = mock(SettingsChangeListener.class);
        setting.addListener(mockListener);

        setting.notifyMultiTenancyListeners(true);
        verify(mockListener).onMultiTenancyEnabledChanged(true);
    }

    @Test
    public void testAgenticMemoryEnabledByDefault() {
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // Should be disabled by default
        assertTrue(setting.isAgenticMemoryEnabled());
    }

    @Test
    public void testRemoteAgenticMemoryDisabledByDefault() {
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertFalse(setting.isRemoteAgenticMemoryEnabled());
    }

    @Test
    public void testRemoteAgenticMemoryCanBeEnabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.remote_agentic_memory_enabled", true).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertTrue(setting.isRemoteAgenticMemoryEnabled());
    }

    @Test
    public void testRemoteAgenticMemoryCanBeDisabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.remote_agentic_memory_enabled", false).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertFalse(setting.isRemoteAgenticMemoryEnabled());
    }

    @Test
    public void testAgenticMemoryCanBeEnabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.agentic_memory_enabled", true).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertTrue(setting.isAgenticMemoryEnabled());
    }

    @Test
    public void testAgenticMemoryCanBeDisabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.agentic_memory_enabled", false).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertFalse(setting.isAgenticMemoryEnabled());
    }

    @Test
    public void testAgenticSearchTemplateDisabledByDefault() {
        assertFalse(new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY).isAgenticSearchTemplateEnabled());
    }

    @Test
    public void testAgenticSearchTemplateCanBeEnabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.agentic_search_template_enabled", true).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertTrue(setting.isAgenticSearchTemplateEnabled());
    }

    @Test
    public void testAgenticSearchTemplateDisabledWithMultiTenancy() {
        // Templates are not yet tenant-scoped, so the feature stays off on a multi-tenant node even when enabled.
        Settings settings = Settings
            .builder()
            .put("plugins.ml_commons.agentic_search_template_enabled", true)
            .put("plugins.ml_commons.multi_tenancy_enabled", true)
            .build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertFalse(setting.isAgenticSearchTemplateEnabled());
    }

    @Test
    public void testLocalModelDisabledWithMultiTenancy() {
        // Model chunks and loaded models have no tenant isolation, so local models stay off on a multi-tenant node.
        Settings settings = Settings
            .builder()
            .put("plugins.ml_commons.local_model.enabled", true)
            .put("plugins.ml_commons.multi_tenancy_enabled", true)
            .build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertFalse(setting.isLocalModelEnabled());
    }

    @Test
    public void testLocalModelDynamicUpdate_staysDisabledWithMultiTenancy() {
        Settings settings = Settings.builder().put("plugins.ml_commons.multi_tenancy_enabled", true).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.local_model.enabled", true).build());

        assertFalse(setting.isLocalModelEnabled());
    }

    @Test
    public void testAgenticSearchTemplateDynamicUpdate_staysDisabledWithMultiTenancy() {
        Settings settings = Settings.builder().put("plugins.ml_commons.multi_tenancy_enabled", true).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.agentic_search_template_enabled", true).build());

        assertFalse(setting.isAgenticSearchTemplateEnabled());
    }

    @Test
    public void testMemoryRetentionDisabledByDefault() {
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // Retention is opt-in: the kill switch defaults to false so nothing is deleted until an operator turns it on.
        assertFalse(setting.isMemoryRetentionEnabled());
    }

    @Test
    public void testMemoryRetentionCanBeDisabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.memory.retention_enabled", false).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertFalse(setting.isMemoryRetentionEnabled());
    }

    @Test
    public void testMemoryRetentionDynamicUpdate() {
        // Default is false; construct disabled, then dynamically flip the kill switch on (a real change from the default).
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertFalse(setting.isMemoryRetentionEnabled());

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.memory.retention_enabled", true).build());

        assertTrue(setting.isMemoryRetentionEnabled());
    }

    @Test
    public void testVertexAIConnectorDisabledByDefault() {
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // The Vertex AI (google_cloud) connector is opt-in: the flag defaults to false.
        assertFalse(setting.isVertexAIConnectorEnabled());
    }

    @Test
    public void testVertexAIConnectorCanBeEnabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.connector.vertexai_enabled", true).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertTrue(setting.isVertexAIConnectorEnabled());
    }

    @Test
    public void testVertexAIConnectorCanBeDisabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.connector.vertexai_enabled", false).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertFalse(setting.isVertexAIConnectorEnabled());
    }

    @Test
    public void testVertexAIConnectorDynamicUpdate() {
        // Default is false; construct disabled, then dynamically flip the flag on.
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertFalse(setting.isVertexAIConnectorEnabled());

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.connector.vertexai_enabled", true).build());

        assertTrue(setting.isVertexAIConnectorEnabled());
    }

    @Test
    public void testVertexAIAdcDisabledByDefault() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);

        // Application default credentials lend the node's identity, so they are opt-in on top of vertexai_enabled.
        assertFalse(setting.isVertexAIAdcEnabled());
    }

    @Test
    public void testVertexAIAdcCanBeEnabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.connector.vertexai_adc_enabled", true).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        assertTrue(setting.isVertexAIAdcEnabled());
    }

    @Test
    public void testVertexAIAdcDynamicUpdate() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);
        assertFalse(setting.isVertexAIAdcEnabled());

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.connector.vertexai_adc_enabled", true).build());
        assertTrue(setting.isVertexAIAdcEnabled());

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.connector.vertexai_adc_enabled", false).build());
        assertFalse(setting.isVertexAIAdcEnabled());
    }

    @Test
    public void testConnectorAuthSettingsDefaults() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);

        assertFalse(setting.isConnectorAuthEnabled());
        assertTrue(setting.getTrustedOAuth2TokenEndpoints().matches(AuthTestFixtures.TOKEN_URL));
        assertFalse(setting.getTrustedOAuth2TokenEndpoints().matches("https://idp.corp.example/token"));
        assertEquals(3600, setting.getOAuth2TokenCacheMaxSeconds());
        assertTrue(setting.getOAuth2ExtensionGrants().admits(AuthTestFixtures.APIKEY_GRANT));
        assertFalse(setting.getOAuth2ExtensionGrants().admits("urn:ietf:params:oauth:grant-type:token-exchange"));
    }

    @Test
    public void testConnectorAuthSettingsDynamicUpdate() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);
        TokenEndpointAllowlist before = setting.getTrustedOAuth2TokenEndpoints();

        mockClusterSettings
            .applySettings(
                Settings
                    .builder()
                    .put("plugins.ml_commons.connector.auth_enabled", true)
                    .putList("plugins.ml_commons.trusted_oauth2_token_endpoints_regex", "^https://idp\\.corp\\.example/token$")
                    .put("plugins.ml_commons.connector.oauth2_token_cache_max_seconds", 600)
                    .putList("plugins.ml_commons.connector.oauth2_extension_grants", "https://idp.corp.example/grants/api-key")
                    .build()
            );

        assertTrue(setting.isConnectorAuthEnabled());
        TokenEndpointAllowlist after = setting.getTrustedOAuth2TokenEndpoints();
        assertNotSame(before, after);
        assertTrue(after.matches("https://idp.corp.example/token"));
        assertFalse(after.matches(AuthTestFixtures.TOKEN_URL));
        assertEquals(600, setting.getOAuth2TokenCacheMaxSeconds());
        assertTrue(setting.getOAuth2ExtensionGrants().admits("https://idp.corp.example/grants/api-key"));
        assertFalse(setting.getOAuth2ExtensionGrants().admits(AuthTestFixtures.APIKEY_GRANT));
    }

    @Test
    public void testStaticMetricCollectionSettingChangeNotifiesListeners() {
        Settings settings = Settings.builder().put("plugins.ml_commons.metrics_static_collection_enabled", false).build();

        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        SettingsChangeListener mockListener = mock(SettingsChangeListener.class);
        setting.addListener(mockListener);

        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.metrics_static_collection_enabled", true).build());

        verify(mockListener).onStaticMetricCollectionEnabledChanged(true);
        assertTrue(setting.isStaticMetricCollectionEnabled());
    }

    @Test
    public void testMaxJsonSizeDefaultValue() {
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // Default value should be 100MB
        assertEquals(100_000_000, setting.getMaxJsonSize());
    }

    @Test
    public void testMaxJsonSizeCustomValue() {
        Settings settings = Settings.builder().put("plugins.ml_commons.max_json_size", 50_000_000).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertEquals(50_000_000, setting.getMaxJsonSize());
    }

    @Test
    public void testMaxJsonSizeUnlimited() {
        Settings settings = Settings.builder().put("plugins.ml_commons.max_json_size", -1).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // -1 means unlimited
        assertEquals(-1, setting.getMaxJsonSize());
    }

    @Test
    public void testMaxJsonSizeDynamicUpdate() {
        Settings settings = Settings.builder().put("plugins.ml_commons.max_json_size", 100_000_000).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertEquals(100_000_000, setting.getMaxJsonSize());

        // Update the setting dynamically
        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.max_json_size", 75_000_000).build());

        assertEquals(75_000_000, setting.getMaxJsonSize());
    }

    @Test
    public void testMcpHeaderPassthroughDisabledByDefault() {
        Settings settings = Settings.EMPTY;
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // Should be disabled by default
        assertFalse(setting.isMcpHeaderPassthroughEnabled());
    }

    @Test
    public void testMcpHeaderPassthroughCanBeEnabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.mcp_header_passthrough_enabled", true).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertTrue(setting.isMcpHeaderPassthroughEnabled());
    }

    @Test
    public void testMcpHeaderPassthroughCanBeDisabled() {
        Settings settings = Settings.builder().put("plugins.ml_commons.mcp_header_passthrough_enabled", false).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertFalse(setting.isMcpHeaderPassthroughEnabled());
    }

    @Test
    public void testMcpHeaderPassthroughDynamicUpdate() {
        Settings settings = Settings.builder().put("plugins.ml_commons.mcp_header_passthrough_enabled", false).build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        assertFalse(setting.isMcpHeaderPassthroughEnabled());

        // Update the setting dynamically to enable
        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.mcp_header_passthrough_enabled", true).build());

        assertTrue(setting.isMcpHeaderPassthroughEnabled());

        // Update the setting dynamically to disable again
        mockClusterSettings.applySettings(Settings.builder().put("plugins.ml_commons.mcp_header_passthrough_enabled", false).build());

        assertFalse(setting.isMcpHeaderPassthroughEnabled());
    }

    @Test
    public void testLegacyActionUrlOriginEnabledByDefault_andFollowsTheSetting() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);
        assertTrue(setting.isLegacyActionUrlOriginEnabled());
        mockClusterSettings
            .applySettings(Settings.builder().put("plugins.ml_commons.connector.legacy_action_url_origin_enabled", false).build());
        assertFalse(setting.isLegacyActionUrlOriginEnabled());
    }

    @Test
    public void testTrustedConnectorEndpointsRegexDefaultValue() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);

        assertEquals(
            MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.get(Settings.EMPTY),
            setting.getTrustedConnectorEndpointsRegex()
        );
    }

    @Test
    public void testTrustedConnectorEndpointsRegexIsReadOnly() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);

        assertThrows(UnsupportedOperationException.class, () -> setting.getTrustedConnectorEndpointsRegex().add("^.*$"));
    }

    @Test
    public void testTrustedConnectorEndpointsRegexDynamicUpdateReachesPreviouslyReturnedList() {
        Settings settings = Settings
            .builder()
            .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://a\\.com/.*$", "^https://b\\.com/.*$")
            .build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // Deployed remote models keep the list they were given at deploy time.
        List<String> heldByDeployedModel = setting.getTrustedConnectorEndpointsRegex();
        assertEquals(List.of("^https://a\\.com/.*$", "^https://b\\.com/.*$"), heldByDeployedModel);

        // Overlapping update: one pattern removed, one kept, one added.
        mockClusterSettings
            .applySettings(
                Settings
                    .builder()
                    .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://b\\.com/.*$", "^https://c\\.com/.*$")
                    .build()
            );
        assertEquals(List.of("^https://b\\.com/.*$", "^https://c\\.com/.*$"), heldByDeployedModel);

        // Disjoint update.
        mockClusterSettings
            .applySettings(
                Settings.builder().putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://d\\.com/.*$").build()
            );
        assertEquals(List.of("^https://d\\.com/.*$"), heldByDeployedModel);
        assertEquals(List.of("^https://d\\.com/.*$"), setting.getTrustedConnectorEndpointsRegex());
    }

    @Test
    public void testTrustedConnectorEndpointsRegexDynamicUpdateToEmpty() {
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, Settings.EMPTY);
        List<String> heldByDeployedModel = setting.getTrustedConnectorEndpointsRegex();
        assertFalse(heldByDeployedModel.isEmpty());

        mockClusterSettings.applySettings(Settings.builder().putList("plugins.ml_commons.trusted_connector_endpoints_regex").build());

        assertTrue(heldByDeployedModel.isEmpty());
    }

    @Test
    public void testTrustedConnectorEndpointsRegexDynamicUpdateDropsDuplicates() {
        Settings settings = Settings
            .builder()
            .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://a\\.com/.*$")
            .build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        mockClusterSettings
            .applySettings(
                Settings
                    .builder()
                    .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://b\\.com/.*$", "^https://b\\.com/.*$")
                    .build()
            );

        assertEquals(List.of("^https://b\\.com/.*$"), setting.getTrustedConnectorEndpointsRegex());
    }

    @Test
    public void testTrustedConnectorEndpointsRegexDynamicUpdateKeepsConfiguredOrder() {
        Settings settings = Settings
            .builder()
            .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://a\\.com/.*$")
            .build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);
        List<String> heldByDeployedModel = setting.getTrustedConnectorEndpointsRegex();

        mockClusterSettings
            .applySettings(
                Settings
                    .builder()
                    .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://b\\.com/.*$", "^https://a\\.com/.*$")
                    .build()
            );

        assertEquals(List.of("^https://b\\.com/.*$", "^https://a\\.com/.*$"), heldByDeployedModel);
    }

    @Test
    public void testTrustedConnectorEndpointsRegexIterationUsesOneSnapshot() {
        Settings settings = Settings
            .builder()
            .putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://a\\.com/.*$", "^https://b\\.com/.*$")
            .build();
        MLFeatureEnabledSetting setting = new MLFeatureEnabledSetting(mockClusterService, settings);

        // An update that lands while a request is checking its URL doesn't change the patterns that check sees.
        Iterator<String> inFlight = setting.getTrustedConnectorEndpointsRegex().iterator();
        assertEquals("^https://a\\.com/.*$", inFlight.next());
        mockClusterSettings
            .applySettings(
                Settings.builder().putList("plugins.ml_commons.trusted_connector_endpoints_regex", "^https://c\\.com/.*$").build()
            );
        assertEquals("^https://b\\.com/.*$", inFlight.next());
        assertFalse(inFlight.hasNext());

        assertEquals(List.of("^https://c\\.com/.*$"), setting.getTrustedConnectorEndpointsRegex());
    }
}
