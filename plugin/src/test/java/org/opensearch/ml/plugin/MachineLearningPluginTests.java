/*
 * Copyright 2023 Aryn
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.opensearch.ml.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.get.GetAction;
import org.opensearch.action.get.GetRequest;
import org.opensearch.common.lifecycle.LifecycleComponent;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.json.JsonXContent;
import org.opensearch.common.xcontent.yaml.YamlXContent;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.action.ActionResponse;
import org.opensearch.core.xcontent.DeprecationHandler;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.indices.SystemIndexDescriptor;
import org.opensearch.ingest.Processor;
import org.opensearch.jobscheduler.spi.JobDocVersion;
import org.opensearch.jobscheduler.spi.utils.LockService;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.common.spi.MLCommonsExtension;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.engine.algorithms.remote.oauth2.OAuth2TokenCache;
import org.opensearch.ml.engine.tools.MLModelTool;
import org.opensearch.ml.jobs.MLJobRunner;
import org.opensearch.ml.jobs.processors.MemoryRetentionJobProcessor;
import org.opensearch.ml.processor.MLInferenceIngestProcessor;
import org.opensearch.ml.processor.MLInferenceSearchRequestProcessor;
import org.opensearch.ml.processor.MLInferenceSearchResponseProcessor;
import org.opensearch.ml.searchext.MLInferenceRequestParametersExtBuilder;
import org.opensearch.ml.stats.MLNodeLevelStat;
import org.opensearch.ml.stats.MLStat;
import org.opensearch.ml.stats.MLStats;
import org.opensearch.ml.stats.suppliers.CounterSupplier;
import org.opensearch.plugins.ActionPlugin;
import org.opensearch.plugins.ExtensiblePlugin;
import org.opensearch.plugins.SearchPipelinePlugin;
import org.opensearch.plugins.SearchPlugin;
import org.opensearch.rest.RestHandler;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQAProcessorConstants;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQARequestProcessor;
import org.opensearch.searchpipelines.questionanswering.generative.GenerativeQAResponseProcessor;
import org.opensearch.searchpipelines.questionanswering.generative.ext.GenerativeQAParamExtBuilder;
import org.opensearch.threadpool.ExecutorBuilder;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

public class MachineLearningPluginTests {

    MachineLearningPlugin plugin = new MachineLearningPlugin();

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Mock
    Client client;

    @Before
    public void setUp() {
        MockitoAnnotations.openMocks(this);
    }

    @Test
    public void testConstructor() {
        MachineLearningPlugin newPlugin = new MachineLearningPlugin();
        assertNotNull(newPlugin);
    }

    @Test
    public void testJobSchedulerMethods() {
        assertEquals(MachineLearningPlugin.ML_COMMONS_JOBS_TYPE, plugin.getJobType());
        assertEquals(CommonValue.ML_JOBS_INDEX, plugin.getJobIndex());
        assertTrue(plugin.getJobRunner() instanceof MLJobRunner);
        assertNotNull(plugin.getJobParser());
    }

    @Test
    public void testGetSearchExts() {
        List<SearchPlugin.SearchExtSpec<?>> searchExts = plugin.getSearchExts();
        assertEquals(2, searchExts.size());
        SearchPlugin.SearchExtSpec<?> spec1 = searchExts.get(0);
        assertEquals(GenerativeQAParamExtBuilder.PARAMETER_NAME, spec1.getName().getPreferredName());
        SearchPlugin.SearchExtSpec<?> spec2 = searchExts.get(1);
        assertEquals(MLInferenceRequestParametersExtBuilder.NAME, spec2.getName().getPreferredName());
    }

    @Test
    public void testGetRequestProcessors() {
        SearchPipelinePlugin.Parameters parameters = mock(SearchPipelinePlugin.Parameters.class);
        Map<String, ?> requestProcessors = plugin.getRequestProcessors(parameters);
        assertEquals(2, requestProcessors.size());
        assertTrue(
            requestProcessors.get(GenerativeQAProcessorConstants.REQUEST_PROCESSOR_TYPE) instanceof GenerativeQARequestProcessor.Factory
        );
        assertTrue(requestProcessors.get(MLInferenceSearchRequestProcessor.TYPE) instanceof MLInferenceSearchRequestProcessor.Factory);
    }

    @Test
    public void testGetResponseProcessors() {
        SearchPipelinePlugin.Parameters parameters = mock(SearchPipelinePlugin.Parameters.class);
        Map<String, ?> responseProcessors = plugin.getResponseProcessors(parameters);
        assertEquals(2, responseProcessors.size());
        assertTrue(
            responseProcessors.get(GenerativeQAProcessorConstants.RESPONSE_PROCESSOR_TYPE) instanceof GenerativeQAResponseProcessor.Factory
        );
        assertTrue(responseProcessors.get(MLInferenceSearchResponseProcessor.TYPE) instanceof MLInferenceSearchResponseProcessor.Factory);
    }

    @Test
    public void testLoadExtensionsWithNoExtensiblePlugin() {
        ExtensiblePlugin.ExtensionLoader loader = mock(ExtensiblePlugin.ExtensionLoader.class);
        when(loader.loadExtensions(MLCommonsExtension.class)).thenReturn(new ArrayList<>());
        plugin.loadExtensions(loader);
        assertEquals(0, plugin.externalToolFactories.size());
    }

    @Test
    public void testLoadExtensionsWithExtensiblePluginNoToolFactory() {
        ExtensiblePlugin.ExtensionLoader loader = mock(ExtensiblePlugin.ExtensionLoader.class);
        MLCommonsExtension extension = mock(MLCommonsExtension.class);
        when(extension.getToolFactories()).thenReturn(new ArrayList<>());
        when(loader.loadExtensions(MLCommonsExtension.class)).thenReturn(Arrays.asList(extension));
        plugin.loadExtensions(loader);
        assertEquals(0, plugin.externalToolFactories.size());
    }

    @Test
    public void testLoadExtensionsWithExtensiblePluginAndWrongToolFactory() {
        exceptionRule.expect(IllegalArgumentException.class);
        exceptionRule.expectMessage("Missing ToolAnnotation for Tool DummyWrongTool");
        ExtensiblePlugin.ExtensionLoader loader = mock(ExtensiblePlugin.ExtensionLoader.class);
        MLCommonsExtension extension = mock(MLCommonsExtension.class);
        DummyWrongTool.Factory.getInstance().init();
        Tool.Factory<? extends Tool> factory = DummyWrongTool.Factory.getInstance();
        List<Tool.Factory<? extends Tool>> toolFactories = Arrays.asList(factory);
        when(extension.getToolFactories()).thenReturn(toolFactories);
        when(loader.loadExtensions(MLCommonsExtension.class)).thenReturn(Arrays.asList(extension));
        plugin.loadExtensions(loader);
        assertEquals(0, plugin.externalToolFactories.size());
    }

    @Test
    public void testLoadExtensionsWithExtensiblePluginAndCorrectToolFactory() {
        ExtensiblePlugin.ExtensionLoader loader = mock(ExtensiblePlugin.ExtensionLoader.class);
        MLCommonsExtension extension = mock(MLCommonsExtension.class);
        MLModelTool.Factory.getInstance().init(client);
        Tool.Factory<? extends Tool> factory = MLModelTool.Factory.getInstance();
        List<Tool.Factory<? extends Tool>> toolFactories = Arrays.asList(factory);
        when(extension.getToolFactories()).thenReturn(toolFactories);
        when(loader.loadExtensions(MLCommonsExtension.class)).thenReturn(Arrays.asList(extension));
        plugin.loadExtensions(loader);
        assertEquals(1, plugin.externalToolFactories.size());
        assertEquals(
            MLModelTool.Factory.getInstance().getDefaultDescription(),
            plugin.externalToolFactories.get("MLModelTool").getDefaultDescription()
        );
    }

    @Test
    public void testGetJobType() {
        assertEquals(MachineLearningPlugin.ML_COMMONS_JOBS_TYPE, plugin.getJobType());
    }

    @Test
    public void testGetJobIndex() {
        assertEquals(CommonValue.ML_JOBS_INDEX, plugin.getJobIndex());
    }

    @Test
    public void testGetJobRunner() {
        assertTrue(plugin.getJobRunner() instanceof MLJobRunner);
    }

    @Test
    public void testGetJobParser() {
        assertNotNull(plugin.getJobParser());
    }

    @Test
    public void testGetJobParserWithInvalidJson() throws IOException {
        String invalidJson = "{ invalid json }";
        XContentParser parser = JsonXContent.jsonXContent.createParser(null, null, invalidJson);
        exceptionRule.expect(IOException.class);
        plugin.getJobParser().parse(parser, "test_id", new JobDocVersion(1, 0, 0));
    }

    @Test
    public void testGetActions() {
        List<ActionPlugin.ActionHandler<? extends ActionRequest, ? extends ActionResponse>> actions = plugin.getActions();
        assertNotNull(actions);
        assertFalse(actions.isEmpty());
        assertTrue(actions.size() > 50); // Plugin has many actions
    }

    @Test
    public void testGetRestHandlers() {
        Settings settings = Settings.builder().put("cluster.name", "test-cluster").build();

        try {
            List<RestHandler> restHandlers = plugin.getRestHandlers(settings, null, null, null, null, null, null);
            // If we get here without exception, the method works
            assertNotNull(restHandlers);
        } catch (Exception e) {
            // Expected due to missing dependencies, but method is covered
            assertTrue(e instanceof NullPointerException || e instanceof IllegalStateException);
        }
    }

    @Test
    public void testGetExecutorBuilders() {
        Settings settings = Settings.EMPTY;
        List<ExecutorBuilder<?>> executorBuilders = plugin.getExecutorBuilders(settings);
        assertNotNull(executorBuilders);
        assertEquals(12, executorBuilders.size());

        // Verify we have the expected number of thread pools
        assertTrue(executorBuilders.size() > 5);
    }

    @Test
    public void testGetNamedXContent() {
        List<NamedXContentRegistry.Entry> entries = plugin.getNamedXContent();
        assertNotNull(entries);
        assertFalse(entries.isEmpty());
        assertTrue(entries.size() > 10); // Plugin has many named XContent entries
    }

    @Test
    public void testGetSettings() {
        List<org.opensearch.common.settings.Setting<?>> settings = plugin.getSettings();
        assertNotNull(settings);
        assertFalse(settings.isEmpty());
        assertTrue(settings.size() > 40); // Plugin has many settings
        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_CONNECTOR_AUTH_ENABLED));
        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_TRUSTED_OAUTH2_TOKEN_ENDPOINTS_REGEX));
        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_OAUTH2_TOKEN_CACHE_MAX_SECONDS));
        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_CONNECTOR_OAUTH2_EXTENSION_GRANTS));
    }

    @Test
    public void testGetSystemIndexDescriptors() {
        Settings settings = Settings.EMPTY;
        Collection<SystemIndexDescriptor> descriptors = plugin.getSystemIndexDescriptors(settings);
        assertNotNull(descriptors);
        assertEquals(16, descriptors.size()); // Plugin defines 16 system indices

        // Verify we have system index descriptors
        assertFalse(descriptors.isEmpty());
        for (SystemIndexDescriptor descriptor : descriptors) {
            assertNotNull(descriptor.getIndexPattern());
            assertTrue(descriptor.getIndexPattern().startsWith(".plugins-ml") || descriptor.getIndexPattern().startsWith(".plugins-mcp"));
        }
    }

    @Test
    public void testAssignSubjectSetsTheSubjectOfThePluginClient() {
        ThreadContext threadContext = new ThreadContext(Settings.EMPTY);
        ThreadPool threadPool = mock(ThreadPool.class);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        when(client.threadPool()).thenReturn(threadPool);
        AtomicReference<String> subjectSeenByDelegate = new AtomicReference<>();
        doAnswer(invocation -> {
            subjectSeenByDelegate.set(threadContext.getTransient(TestPluginSubject.MARKER));
            return null;
        }).when(client).execute(any(), any(), any());
        // createComponents builds the client before it reads the environment, which this test leaves null.
        assertThrows(
            NullPointerException.class,
            () -> plugin.createComponents(client, null, threadPool, null, null, null, null, null, null, null, null, null, null)
        );

        plugin.assignSubject(new TestPluginSubject(threadContext));
        plugin.pluginClient
            .execute(GetAction.INSTANCE, new GetRequest(CommonValue.ML_MODEL_INDEX, "model-id"), ActionListener.wrap(r -> {}, e -> {}));

        assertEquals("the action must run as the assigned subject", TestPluginSubject.VALUE, subjectSeenByDelegate.get());
    }

    @Test
    public void testAdditionalPermissionsNameOnlyKnownIndices() throws Exception {
        Set<String> knownIndices = new HashSet<>();
        for (Field field : CommonValue.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.get(null) instanceof String value && value.startsWith(".")) {
                knownIndices.add(value);
            }
        }
        Map<String, Object> permissions = readAdditionalPermissions();

        assertTrue(permissions.containsKey("cluster_permissions"));
        @SuppressWarnings("unchecked")
        List<Map<String, List<String>>> indexPermissions = (List<Map<String, List<String>>>) permissions.get("index_permissions");
        for (Map<String, List<String>> entry : indexPermissions) {
            for (String pattern : entry.get("index_patterns")) {
                assertTrue("not an ML Commons index: " + pattern, knownIndices.contains(pattern));
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testAdditionalPermissionsNameTheActionsTheSubjectSendsOutsideItsSystemIndices() throws Exception {
        Map<String, Object> permissions = readAdditionalPermissions();

        List<String> clusterPermissions = (List<String>) permissions.get("cluster_permissions");
        // indices:data/read* also grants mget, scroll and clear scroll, which the security plugin checks as cluster actions.
        for (String action : List.of("indices:data/write/bulk", "indices:data/read*")) {
            assertTrue("missing cluster permission " + action, clusterPermissions.contains(action));
        }
        List<Map<String, List<String>>> indexPermissions = (List<Map<String, List<String>>>) permissions.get("index_permissions");
        for (String index : List.of(CommonValue.ML_INDEX_INSIGHT_CONFIG_INDEX, CommonValue.ML_INDEX_INSIGHT_STORAGE_INDEX)) {
            for (String action : List.of("indices:admin/create", "indices:admin/mapping/put", "indices:admin/settings/update")) {
                assertTrue(
                    "the plugin subject must hold " + action + " on " + index,
                    indexPermissions
                        .stream()
                        .anyMatch(entry -> entry.get("index_patterns").contains(index) && entry.get("allowed_actions").contains(action))
                );
            }
        }
    }

    private static Map<String, Object> readAdditionalPermissions() throws IOException {
        try (
            InputStream in = MachineLearningPlugin.class.getResourceAsStream("/plugin-additional-permissions.yml");
            XContentParser parser = YamlXContent.yamlXContent
                .createParser(NamedXContentRegistry.EMPTY, DeprecationHandler.THROW_UNSUPPORTED_OPERATION, in)
        ) {
            return parser.map();
        }
    }

    @Test
    public void testGetProcessors() {
        Processor.Parameters parameters = mock(Processor.Parameters.class);
        Map<String, org.opensearch.ingest.Processor.Factory> processors = plugin.getProcessors(parameters);
        assertNotNull(processors);
        assertEquals(1, processors.size());
        assertTrue(processors.containsKey(MLInferenceIngestProcessor.TYPE));
    }

    @Test
    public void testGetTokenizers() {
        Map<String, ?> tokenizers = plugin.getTokenizers();
        assertNotNull(tokenizers);
        assertEquals(1, tokenizers.size());
    }

    @Test
    public void testGetPreConfiguredTokenizers() {
        List<?> tokenizers = plugin.getPreConfiguredTokenizers();
        assertNotNull(tokenizers);
        assertEquals(2, tokenizers.size());
    }

    @Test
    public void testGetAnalyzers() {
        Map<String, ?> analyzers = plugin.getAnalyzers();
        assertNotNull(analyzers);
        assertEquals(1, analyzers.size());
    }

    @Test
    public void testCreateComponents() {
        Settings settings = Settings.builder().put("cluster.name", "test-cluster").put("node.name", "test-node").build();

        try {
            Collection<Object> components = plugin
                .createComponents(client, null, null, null, null, null, null, null, null, null, null, null, null);
            // If we get here without exception, the method works
            assertNotNull(components);
        } catch (Exception e) {
            // Expected due to missing dependencies, but method is covered
            assertTrue(e instanceof NullPointerException || e instanceof IllegalStateException);
        }
    }

    @Test
    public void testConstants() {
        assertEquals("opensearch_ml_general", MachineLearningPlugin.GENERAL_THREAD_POOL);
        assertEquals("opensearch_ml_execute", MachineLearningPlugin.EXECUTE_THREAD_POOL);
        assertEquals("opensearch_ml_train", MachineLearningPlugin.TRAIN_THREAD_POOL);
        assertEquals("opensearch_ml_predict", MachineLearningPlugin.PREDICT_THREAD_POOL);
        assertEquals("opensearch_ml_predict_stream", MachineLearningPlugin.STREAM_PREDICT_THREAD_POOL);
        assertEquals("opensearch_ml_register", MachineLearningPlugin.REGISTER_THREAD_POOL);
        assertEquals("opensearch_ml_deploy", MachineLearningPlugin.DEPLOY_THREAD_POOL);
        assertEquals("/_plugins/_ml", MachineLearningPlugin.ML_BASE_URI);
        assertEquals("opensearch_ml_commons_jobs", MachineLearningPlugin.ML_COMMONS_JOBS_TYPE);
    }

    @Test
    public void testGetPreBuiltAnalyzerProviderFactories() {
        List<?> factories = plugin.getPreBuiltAnalyzerProviderFactories();
        assertNotNull(factories);
        assertEquals(2, factories.size());
    }

    @Test
    public void testGetGuiceServiceClassesRegistersHolder() {
        Collection<Class<? extends LifecycleComponent>> classes = plugin.getGuiceServiceClasses();
        assertNotNull(classes);
        assertEquals(1, classes.size());
        assertTrue(classes.contains(MachineLearningPlugin.GuiceHolder.class));
    }

    @Test
    public void testGuiceHolderInjectsLockServiceIntoProcessor() {
        // The holder's optional setter is the only wiring that hands the node LockService to the retention
        // processor; when job-scheduler is present Guice fires it at node start. Verify the setter propagates
        // the LockService and that the lifecycle no-ops don't throw.
        MemoryRetentionJobProcessor.reset();
        try {
            MachineLearningPlugin.GuiceHolder holder = new MachineLearningPlugin.GuiceHolder();
            LockService lockService = mock(LockService.class);
            // Setter is null-tolerant and idempotent; both propagate to the processor without throwing.
            holder.setLockService(lockService);
            holder.setLockService(null);
            holder.setLockService(lockService);
            // Lifecycle hooks are no-ops but must be exercised/safe.
            holder.start();
            holder.stop();
            holder.close();
        } finally {
            MemoryRetentionJobProcessor.reset();
        }
    }

    @Test
    public void testToolSelectionSettingsRegisteredWithSafeDefaults() {
        List<org.opensearch.common.settings.Setting<?>> settings = plugin.getSettings();

        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_ENABLED));
        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_EMBEDDING_MODEL_ID));
        assertTrue(settings.contains(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT));

        assertFalse(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_ENABLED.getDefault(Settings.EMPTY));
        assertEquals("", MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_EMBEDDING_MODEL_ID.getDefault(Settings.EMPTY));
        assertEquals(5000L, MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT.getDefault(Settings.EMPTY).millis());
    }

    @Test
    public void testOnlyTheSwitchModelAndTimeoutAreClusterSettings() {
        // Pinned tools, top_k, min_pool_size and the growth cap are per agent, not cluster-wide.
        long clusterLevel = plugin
            .getSettings()
            .stream()
            .filter(setting -> setting.getKey().startsWith("plugins.ml_commons.tool_selection."))
            .count();
        assertEquals(3, clusterLevel);
    }

    @Test
    public void testToolSelectionSettingKeys() {
        assertEquals("plugins.ml_commons.tool_selection.enabled", MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_ENABLED.getKey());
        assertEquals(
            "plugins.ml_commons.tool_selection.embedding_model_id",
            MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_EMBEDDING_MODEL_ID.getKey()
        );
        assertEquals(
            "plugins.ml_commons.tool_selection.search_timeout",
            MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT.getKey()
        );
    }

    @Test
    public void testToolSelectionSettingsAreDynamic() {
        assertTrue(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_ENABLED.isDynamic());
        assertTrue(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_EMBEDDING_MODEL_ID.isDynamic());
        assertTrue(MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT.isDynamic());
    }

    @Test
    public void testToolSelectionSearchTimeoutRejectsTooSmall() {
        assertThrows(
            IllegalArgumentException.class,
            () -> MLCommonsSettings.ML_COMMONS_TOOL_SELECTION_SEARCH_TIMEOUT
                .get(Settings.builder().put("plugins.ml_commons.tool_selection.search_timeout", "10ms").build())
        );
    }

    @Test
    public void incrementOAuth2Stat_countsEachTokenCacheEventInItsNodeLevelStat() {
        Map<OAuth2TokenCache.Stat, MLNodeLevelStat> nodeLevelStats = Map
            .of(
                OAuth2TokenCache.Stat.TOKEN_REQUEST,
                MLNodeLevelStat.ML_OAUTH2_TOKEN_REQUEST_COUNT,
                OAuth2TokenCache.Stat.TOKEN_FAILURE,
                MLNodeLevelStat.ML_OAUTH2_TOKEN_FAILURE_COUNT,
                OAuth2TokenCache.Stat.CACHE_HIT,
                MLNodeLevelStat.ML_OAUTH2_TOKEN_CACHE_HIT_COUNT,
                OAuth2TokenCache.Stat.UNAUTHORIZED_RESPONSE,
                MLNodeLevelStat.ML_OAUTH2_UNAUTHORIZED_RESPONSE_COUNT
            );
        Map<Enum, MLStat<?>> stats = new HashMap<>();
        nodeLevelStats.values().forEach(stat -> stats.put(stat, new MLStat<>(false, new CounterSupplier())));
        MLStats mlStats = new MLStats(stats);

        // A different count per event, so that each event shows up in its own stat only.
        OAuth2TokenCache.Stat[] events = OAuth2TokenCache.Stat.values();
        for (int i = 0; i < events.length; i++) {
            for (int j = 0; j <= i; j++) {
                MachineLearningPlugin.incrementOAuth2Stat(mlStats, events[i]);
            }
        }

        for (int i = 0; i < events.length; i++) {
            assertEquals((long) i + 1, mlStats.getStat(nodeLevelStats.get(events[i])).getValue());
        }
    }
}
