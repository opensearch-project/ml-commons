/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.memorycontainer;

import static org.opensearch.ml.common.CommonValue.ML_MEMORY_CONTAINER_INDEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_AGENTIC_MEMORY_DISABLED_MESSAGE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_HISTORY_MAX_COUNT;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_LONG_TERM_MAX_COUNT;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_SESSION_MAX_COUNT;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MEMORY_DEFAULT_SESSION_RETENTION_DAYS;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MEMORY_RETENTION_DISABLED_MESSAGE;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.action.support.WriteRequest;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.logging.HeaderWarning;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.memorycontainer.MLMemoryContainer;
import org.opensearch.ml.common.memorycontainer.MemoryConfiguration;
import org.opensearch.ml.common.memorycontainer.MemoryStrategy;
import org.opensearch.ml.common.memorycontainer.MemoryType;
import org.opensearch.ml.common.memorycontainer.RetentionRule;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.memorycontainer.MLCreateMemoryContainerAction;
import org.opensearch.ml.common.transport.memorycontainer.MLCreateMemoryContainerInput;
import org.opensearch.ml.common.transport.memorycontainer.MLCreateMemoryContainerRequest;
import org.opensearch.ml.common.transport.memorycontainer.MLCreateMemoryContainerResponse;
import org.opensearch.ml.common.utils.MLResourceIdUtils;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.helper.MemoryContainerModelValidator;
import org.opensearch.ml.helper.MemoryContainerPipelineHelper;
import org.opensearch.ml.helper.MemoryContainerSharedIndexValidator;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.PutDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import lombok.extern.log4j.Log4j2;

/**
 * Transport action for creating a memory container
 */
@Log4j2
public class TransportCreateMemoryContainerAction extends
    HandledTransportAction<MLCreateMemoryContainerRequest, MLCreateMemoryContainerResponse> {

    private final MLIndicesHandler mlIndicesHandler;
    private final Client client;
    private final SdkClient sdkClient;
    private final ConnectorAccessControlHelper connectorAccessControlHelper;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;
    private final ModelAccessControlHelper modelAccessControlHelper;
    private final MLModelManager mlModelManager;
    private final ClusterService clusterService;

    @Inject
    public TransportCreateMemoryContainerAction(
        TransportService transportService,
        ActionFilters actionFilters,
        Client client,
        SdkClient sdkClient,
        MLIndicesHandler mlIndicesHandler,
        ConnectorAccessControlHelper connectorAccessControlHelper,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        MLModelManager mlModelManager,
        ClusterService clusterService,
        ModelAccessControlHelper modelAccessControlHelper
    ) {
        super(MLCreateMemoryContainerAction.NAME, transportService, actionFilters, MLCreateMemoryContainerRequest::new);
        this.client = client;
        this.sdkClient = sdkClient;
        this.mlIndicesHandler = mlIndicesHandler;
        this.connectorAccessControlHelper = connectorAccessControlHelper;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
        this.mlModelManager = mlModelManager;
        this.clusterService = clusterService;
        this.modelAccessControlHelper = modelAccessControlHelper;
    }

    @Override
    protected void doExecute(Task task, MLCreateMemoryContainerRequest request, ActionListener<MLCreateMemoryContainerResponse> listener) {
        if (!mlFeatureEnabledSetting.isAgenticMemoryEnabled()) {
            log.warn("Agentic memory feature is disabled. Request denied.");
            listener.onFailure(new OpenSearchStatusException(ML_COMMONS_AGENTIC_MEMORY_DISABLED_MESSAGE, RestStatus.FORBIDDEN));
            return;
        }

        MLCreateMemoryContainerInput input = request.getMlCreateMemoryContainerInput();

        // Reject retention_policy when the retention feature is disabled (cluster-level kill switch)
        if (!mlFeatureEnabledSetting.isMemoryRetentionEnabled()
            && input.getConfiguration() != null
            && input.getConfiguration().getRetentionPolicy() != null
            && !input.getConfiguration().getRetentionPolicy().isEmpty()) {
            listener.onFailure(new OpenSearchStatusException(ML_COMMONS_MEMORY_RETENTION_DISABLED_MESSAGE, RestStatus.FORBIDDEN));
            return;
        }

        // Validate tenant ID
        if (!TenantAwareHelper.validateTenantId(mlFeatureEnabledSetting, input.getTenantId(), listener)) {
            return;
        }
        MLResourceIdUtils.validateCustomDocumentId(input.getMemoryContainerId(), "memory container id");

        User user = RestActionUtils.getUserContext(client);
        String tenantId = input.getTenantId();

        // Validate configuration before creating memory container
        validateConfiguration(input.getConfiguration(), user, tenantId, ActionListener.wrap(isValid -> {
            // Emit warning if sessions retention is set on a container with disableSession=true
            emitDisableSessionRetentionWarning(input.getConfiguration());

            // Check if memory container index exists, create if not
            ActionListener<Boolean> indexCheckListener = ActionListener.wrap(created -> {
                try {
                    // Create memory container document with potentially updated configuration
                    MLMemoryContainer memoryContainer = buildMemoryContainer(input, user, tenantId);

                    // Index the memory container document (now includes auto-generated prefix if applicable)
                    indexMemoryContainer(memoryContainer, input.getMemoryContainerId(), ActionListener.wrap(memoryContainerId -> {
                        // Create memory data indices based on semantic storage config
                        createMemoryDataIndices(memoryContainer, user, ActionListener.wrap(actualIndexName -> {
                            listener.onResponse(new MLCreateMemoryContainerResponse(memoryContainerId, "created"));
                        }, listener::onFailure));
                    }, listener::onFailure));

                } catch (Exception e) {
                    log.error("Failed to create memory container", e);
                    listener.onFailure(new OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR));
                }
            }, e -> {
                log.error("Failed to initialize memory container index", e);
                listener.onFailure(new OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR));
            });

            // Initialize memory container index if it doesn't exist
            mlIndicesHandler.initMemoryContainerIndex(indexCheckListener);
        }, listener::onFailure));
    }

    private MLMemoryContainer buildMemoryContainer(MLCreateMemoryContainerInput input, User user, String tenantId) {
        Instant now = Instant.now();

        // Generate IDs for strategies that don't have them (new container creation)
        MemoryConfiguration configuration = input.getConfiguration();
        if (configuration != null && configuration.getStrategies() != null) {
            for (MemoryStrategy strategy : configuration.getStrategies()) {
                if (strategy.getId() == null || strategy.getId().isBlank()) {
                    strategy.setId(MemoryStrategy.generateStrategyId(strategy.getType()));
                }
                // Set enabled to true if not specified (default for new strategies)
                if (strategy.getEnabled() == null) {
                    strategy.setEnabled(true);
                }
            }
        }

        // Auto-apply admin-configured default retention policy when user did not provide one.
        // Gated by the retention kill switch: when retention is disabled we neither accept a user policy
        // (rejected in doExecute) nor stamp an admin default, so no policy is ever written while the feature is off.
        if (mlFeatureEnabledSetting.isMemoryRetentionEnabled()
            && configuration != null
            && !configuration.isRetentionPolicyExplicitlyNull()) {
            Map<MemoryType, RetentionRule> existingPolicy = configuration.getRetentionPolicy();
            if (existingPolicy == null || existingPolicy.isEmpty()) {
                int sessionRetentionDays = clusterService.getClusterSettings().get(ML_COMMONS_MEMORY_DEFAULT_SESSION_RETENTION_DAYS);
                int sessionMaxCount = clusterService.getClusterSettings().get(ML_COMMONS_MEMORY_DEFAULT_SESSION_MAX_COUNT);
                int longTermMaxCount = clusterService.getClusterSettings().get(ML_COMMONS_MEMORY_DEFAULT_LONG_TERM_MAX_COUNT);
                int historyMaxCount = clusterService.getClusterSettings().get(ML_COMMONS_MEMORY_DEFAULT_HISTORY_MAX_COUNT);

                boolean anyConfigured = sessionRetentionDays > 0 || sessionMaxCount > 0 || longTermMaxCount > 0 || historyMaxCount > 0;
                if (anyConfigured) {
                    Map<MemoryType, RetentionRule> defaultPolicy = new EnumMap<>(MemoryType.class);
                    if (sessionRetentionDays > 0 || sessionMaxCount > 0) {
                        defaultPolicy
                            .put(
                                MemoryType.SESSIONS,
                                new RetentionRule(
                                    sessionRetentionDays > 0 ? sessionRetentionDays : null,
                                    sessionMaxCount > 0 ? sessionMaxCount : null
                                )
                            );
                    }
                    if (longTermMaxCount > 0) {
                        defaultPolicy.put(MemoryType.LONG_TERM, new RetentionRule(null, longTermMaxCount));
                    }
                    if (historyMaxCount > 0) {
                        defaultPolicy.put(MemoryType.HISTORY, new RetentionRule(null, historyMaxCount));
                    }
                    configuration.setRetentionPolicy(defaultPolicy);
                    log.info("Auto-applied default retention policy to new container '{}'", input.getName());
                }
            }
        }

        return MLMemoryContainer
            .builder()
            .name(input.getName())
            .description(input.getDescription())
            .owner(user)
            .tenantId(tenantId)
            .createdTime(now)
            .lastUpdatedTime(now)
            .configuration(configuration)
            .backendRoles(input.getBackendRoles())
            .build();
    }

    private void createMemoryDataIndices(MLMemoryContainer container, User user, ActionListener<String> listener) {
        String userId = user != null ? user.getName() : "default";
        MemoryConfiguration configuration = container.getConfiguration();
        String indexPrefix = configuration != null ? configuration.getIndexPrefix() : null;

        // Convert to lowercase as OpenSearch doesn't support uppercase in index names
        final String sessionIndexName = configuration.getSessionIndexName();
        final String workingMemoryIndexName = configuration.getWorkingMemoryIndexName();
        final String longTermMemoryIndexName = configuration.getLongMemoryIndexName();
        final String longTermMemoryHistoryIndexName = configuration.getLongMemoryHistoryIndexName();

        // Decision: strategies present = 4 indices (session/working/long-term/history)
        // No strategies = 2 indices (session/working only)
        if (configuration.getStrategies() == null || configuration.getStrategies().isEmpty()) {
            if (configuration.isDisableSession()) {
                mlIndicesHandler.createWorkingMemoryDataIndex(workingMemoryIndexName, configuration, ActionListener.wrap(success -> {
                    // Return the actual index name that was created
                    // Create the memory data index with appropriate mapping
                    listener.onResponse(workingMemoryIndexName);
                }, listener::onFailure));
            } else {
                mlIndicesHandler.createSessionMemoryDataIndex(sessionIndexName, configuration, ActionListener.wrap(result -> {
                    mlIndicesHandler.createWorkingMemoryDataIndex(workingMemoryIndexName, configuration, ActionListener.wrap(success -> {
                        // Return the actual index name that was created
                        // Create the memory data index with appropriate mapping
                        listener.onResponse(workingMemoryIndexName);
                    }, listener::onFailure));
                }, listener::onFailure));
            }
        } else {
            if (configuration.isDisableSession()) {
                createMemoryIndexes(
                    container,
                    listener,
                    configuration,
                    workingMemoryIndexName,
                    longTermMemoryIndexName,
                    longTermMemoryHistoryIndexName
                );
            } else {
                mlIndicesHandler.createSessionMemoryDataIndex(sessionIndexName, configuration, ActionListener.wrap(result -> {
                    createMemoryIndexes(
                        container,
                        listener,
                        configuration,
                        workingMemoryIndexName,
                        longTermMemoryIndexName,
                        longTermMemoryHistoryIndexName
                    );
                }, listener::onFailure));
            }

        }
    }

    private void createMemoryIndexes(
        MLMemoryContainer container,
        ActionListener<String> listener,
        MemoryConfiguration configuration,
        String workingMemoryIndexName,
        String longTermMemoryIndexName,
        String longTermMemoryHistoryIndexName
    ) {
        mlIndicesHandler.createWorkingMemoryDataIndex(workingMemoryIndexName, configuration, ActionListener.wrap(success -> {
            // Return the actual index name that was created
            // Create the memory data index with appropriate mapping
            createLongTermMemoryIngestPipeline(longTermMemoryIndexName, container.getConfiguration(), ActionListener.wrap(success1 -> {
                if (!configuration.isDisableHistory()) {
                    mlIndicesHandler
                        .createLongTermMemoryHistoryIndex(longTermMemoryHistoryIndexName, configuration, ActionListener.wrap(success2 -> {
                            listener.onResponse(longTermMemoryIndexName);
                        }, listener::onFailure));
                } else {
                    listener.onResponse(longTermMemoryIndexName);
                }
            }, listener::onFailure));
        }, listener::onFailure));
    }

    private void createLongTermMemoryIngestPipeline(String indexName, MemoryConfiguration memoryConfig, ActionListener<Boolean> listener) {
        MemoryContainerPipelineHelper.createLongTermMemoryIngestPipeline(indexName, memoryConfig, mlIndicesHandler, client, listener);
    }

    private void indexMemoryContainer(MLMemoryContainer container, String memoryContainerId, ActionListener<String> listener) {
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            PutDataObjectRequest.Builder putRequestBuilder = PutDataObjectRequest
                .builder()
                .tenantId(container.getTenantId())
                .index(ML_MEMORY_CONTAINER_INDEX)
                .dataObject(container)
                .refreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE);
            if (memoryContainerId != null) {
                putRequestBuilder.id(memoryContainerId).overwriteIfExists(false);
            }
            sdkClient.putDataObjectAsync(putRequestBuilder.build()).whenComplete((r, throwable) -> {
                context.restore();
                if (throwable != null) {
                    Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                    log.error("Failed to index memory container", cause);
                    Exception reported = MLResourceIdUtils
                        .toDocumentAlreadyExistsException(memoryContainerId, "memory container id", cause);
                    if (reported != cause) {
                        listener.onFailure(reported);
                    } else {
                        listener.onFailure(new OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR, cause));
                    }
                } else {
                    try {
                        IndexResponse indexResponse = r.indexResponse();
                        assert indexResponse != null;
                        if (indexResponse.getResult() == DocWriteResponse.Result.CREATED) {
                            String generatedId = indexResponse.getId();
                            log.info("Successfully created memory container with ID: {}", generatedId);
                            listener.onResponse(generatedId);
                        } else {
                            log
                                .error(
                                    "Failed to create memory container - unexpected index response result: {}",
                                    indexResponse.getResult()
                                );
                            listener.onFailure(new OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR));
                        }
                    } catch (Exception e) {
                        log.error("Failed to process index response", e);
                        listener.onFailure(new OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR));
                    }
                }
            });
        } catch (Exception e) {
            log.error("Failed to save memory container", e);
            listener.onFailure(new OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR));
        }
    }

    private void emitDisableSessionRetentionWarning(MemoryConfiguration config) {
        if (config == null) {
            return;
        }
        Map<MemoryType, RetentionRule> retentionPolicy = config.getRetentionPolicy();
        if (config.isDisableSession() && retentionPolicy != null && retentionPolicy.containsKey(MemoryType.SESSIONS)) {
            HeaderWarning
                .addWarning(
                    "sessions retention_policy has no effect when disableSession=true;"
                        + " working memory TTL is governed by cluster setting plugins.ml_commons.memory.working_memory_ttl_days"
                );
        }
    }

    private void validateConfiguration(MemoryConfiguration config, User user, String tenantId, ActionListener<Boolean> listener) {
        // Validate that strategies have required AI models
        try {
            MemoryConfiguration.validateStrategiesRequireModels(config);
            MemoryContainerModelValidator.validateIndexSettings(config);
        } catch (IllegalArgumentException e) {
            log.error("Strategy validation failed: {}", e.getMessage());
            listener.onFailure(e);
            return;
        }

        // Validate strategy types and namespace using centralized validator
        if (config.getStrategies() != null) {
            for (MemoryStrategy strategy : config.getStrategies()) {
                try {
                    MemoryStrategy.validate(strategy);
                } catch (IllegalArgumentException e) {
                    log.error("Strategy validation failed: {}", e.getMessage());
                    listener.onFailure(e);
                    return;
                }
            }
        }

        // Validate LLM model using helper
        MemoryContainerModelValidator.validateLlmModel(config.getLlmId(), mlModelManager, client, ActionListener.wrap(isValid -> {
            // LLM model is valid, now validate embedding model
            MemoryContainerModelValidator
                .validateEmbeddingModel(
                    config.getEmbeddingModelId(),
                    config.getEmbeddingModelType(),
                    mlModelManager,
                    client,
                    ActionListener.wrap(embeddingValid -> {
                        // The plugin later runs these models for anyone using the container, so the caller must be
                        // allowed to run them.
                        MemoryContainerModelValidator
                            .validateModelAccess(
                                MemoryContainerModelValidator.modelIds(config),
                                user,
                                tenantId,
                                mlModelManager,
                                modelAccessControlHelper,
                                mlFeatureEnabledSetting,
                                client,
                                sdkClient,
                                ActionListener
                                    .wrap(
                                        accessValid -> MemoryContainerModelValidator
                                            .validateLlmModels(
                                                MemoryContainerModelValidator.strategyLlmIds(config.getStrategies()),
                                                mlModelManager,
                                                client,
                                                ActionListener.wrap(strategyLlmsValid -> {
                                                    // Models are valid and allowed, now validate shared index compatibility
                                                    MemoryContainerSharedIndexValidator
                                                        .validateSharedIndexCompatibility(
                                                            config,
                                                            config.getLongMemoryIndexName(),
                                                            client,
                                                            ActionListener.wrap(result -> {
                                                                // Validation successful
                                                                listener.onResponse(true);
                                                            }, listener::onFailure)
                                                        );
                                                }, listener::onFailure)
                                            ),
                                        listener::onFailure
                                    )
                            );
                    }, listener::onFailure)
                );
        }, listener::onFailure));
    }

}
