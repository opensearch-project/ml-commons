/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.cluster;

import static org.opensearch.ml.common.CommonValue.CREATE_TIME_FIELD;
import static org.opensearch.ml.common.CommonValue.MASTER_KEY;
import static org.opensearch.ml.common.CommonValue.ML_CONFIG_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_TASK_INDEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_ML_TASK_TIMEOUT_IN_SECONDS;
import static org.opensearch.ml.utils.RestActionUtils.getAllNodes;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.DocWriteRequest;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.index.IndexRequest;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.WriteRequest;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.cluster.node.DiscoveryNode;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.action.ActionListener;
import org.opensearch.index.engine.VersionConflictEngineException;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.RangeQueryBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.MLTask;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.common.MLTaskType;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.sync.MLSyncUpAction;
import org.opensearch.ml.common.transport.sync.MLSyncUpInput;
import org.opensearch.ml.common.transport.sync.MLSyncUpNodeResponse;
import org.opensearch.ml.common.transport.sync.MLSyncUpNodesRequest;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelNodesResponse;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelsAction;
import org.opensearch.ml.common.transport.undeploy.MLUndeployModelsRequest;
import org.opensearch.ml.engine.encryptor.Encryptor;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.plugin.PluginClient;
import org.opensearch.remote.metadata.client.BulkDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.SearchDataObjectRequest;
import org.opensearch.remote.metadata.client.UpdateDataObjectRequest;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.search.SearchHit;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.transport.client.Client;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableMap;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.log4j.Log4j2;

@Log4j2
public class MLSyncUpCron implements Runnable {

    public static final int DEPLOY_MODEL_TASK_GRACE_TIME_IN_MS = 20_000;
    static final int ORPHANED_DEPLOY_TASK_CHECK_EVERY_N_RUNS = 6;
    static final String ORPHANED_DEPLOY_TASK_ERROR =
        "Deploy model task is no longer tracked by any node in the cluster; its coordinating node may have left the cluster";
    private int runCount;
    private Client client;
    private final PluginClient pluginClient;
    private final SdkClient sdkClient;
    private ClusterService clusterService;
    private DiscoveryNodeHelper nodeHelper;
    private MLIndicesHandler mlIndicesHandler;
    private Encryptor encryptor;
    private volatile Boolean mlConfigInited;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;
    @VisibleForTesting
    Semaphore updateModelStateSemaphore;

    /**
     * Models the auto redeployer on this node has queued but not yet redeployed. After a full cluster restart they have
     * no worker node until their turn comes; marking them DEPLOY_FAILED meanwhile would drop them from auto redeploy for
     * good if the cluster manager changes before the queue is done (a new cluster manager only redeploys running models).
     */
    @Setter
    @Getter(AccessLevel.PACKAGE)
    private Supplier<Set<String>> modelsPendingRedeploy = Set::of;

    /**
     * Creates the sync up job.
     *
     * @param client the node client, for the internal ML actions the job sends to the nodes
     * @param pluginClient the client that runs actions as the plugin subject, for the config and task indices
     * @param sdkClient the SdkClient of the node, for the model index
     * @param clusterService the cluster service
     * @param nodeHelper finds the ML nodes
     * @param mlIndicesHandler creates the ML system indices
     * @param encryptor holds the encryption master key
     * @param mlFeatureEnabledSetting the ML feature settings
     */
    public MLSyncUpCron(
        Client client,
        PluginClient pluginClient,
        SdkClient sdkClient,
        ClusterService clusterService,
        DiscoveryNodeHelper nodeHelper,
        MLIndicesHandler mlIndicesHandler,
        Encryptor encryptor,
        MLFeatureEnabledSetting mlFeatureEnabledSetting
    ) {
        this.client = client;
        this.pluginClient = pluginClient;
        this.sdkClient = sdkClient;
        this.clusterService = clusterService;
        this.nodeHelper = nodeHelper;
        this.mlIndicesHandler = mlIndicesHandler;
        this.updateModelStateSemaphore = new Semaphore(1);
        this.mlConfigInited = false;
        this.encryptor = encryptor;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
    }

    @Override
    public void run() {
        initMLConfig();
        if (!clusterService.state().metadata().indices().containsKey(ML_MODEL_INDEX)) {
            // no need to run sync up job if no model index
            log.debug("Skipping sync up job - ML model index not found");
            return;
        }
        log.debug("ML sync job starts");
        DiscoveryNode[] allNodes = nodeHelper.getAllNodes();
        MLSyncUpInput gatherInfoInput = MLSyncUpInput.builder().getDeployedModels(true).build();
        MLSyncUpNodesRequest gatherInfoRequest = new MLSyncUpNodesRequest(allNodes, gatherInfoInput);

        // gather running model/tasks on nodes
        client.execute(MLSyncUpAction.INSTANCE, gatherInfoRequest, ActionListener.wrap(r -> {
            log.debug("Received sync up responses from nodes");
            List<MLSyncUpNodeResponse> responses = r.getNodes();
            if (r.failures() != null && !r.failures().isEmpty()) {
                log
                    .debug(
                        "Received {} failures in the sync up response on nodes. Error messages are {}",
                        r.failures().size(),
                        r.failures().stream().map(Exception::getMessage).collect(Collectors.joining(", "))
                    );
            }
            // key is model id, value is set of worker node ids
            Map<String, Set<String>> modelWorkerNodes = new HashMap<>();
            // key is task id, value is set of worker node ids
            Map<String, Set<String>> runningDeployModelTasks = new HashMap<>();
            // key is model id, value is set of worker node ids
            Map<String, Set<String>> deployingModels = new HashMap<>();
            // key is expired model_id, value is set of worker node ids
            Map<String, Set<String>> expiredModelToNodes = new HashMap<>();
            for (MLSyncUpNodeResponse response : responses) {
                String nodeId = response.getNode().getId();
                log.debug("Processing sync response from node: {}", nodeId);
                String[] expiredModelIds = response.getExpiredModelIds();
                if (expiredModelIds != null && expiredModelIds.length > 0) {
                    Arrays
                        .stream(expiredModelIds)
                        .forEach(modelId -> { expiredModelToNodes.computeIfAbsent(modelId, it -> new HashSet<>()).add(nodeId); });
                }

                String[] deployedModelIds = response.getDeployedModelIds();
                if (deployedModelIds != null) {
                    for (String modelId : deployedModelIds) {
                        Set<String> workerNodes = modelWorkerNodes.computeIfAbsent(modelId, it -> new HashSet<>());
                        workerNodes.add(nodeId);
                    }
                }
                String[] runningModelIds = response.getRunningDeployModelIds();
                if (runningModelIds != null) {
                    for (String modelId : runningModelIds) {
                        Set<String> workerNodes = deployingModels.computeIfAbsent(modelId, it -> new HashSet<>());
                        workerNodes.add(nodeId);
                    }
                }

                String[] runningDeployModelTaskIds = response.getRunningDeployModelTaskIds();
                if (runningDeployModelTaskIds != null) {
                    for (String taskId : runningDeployModelTaskIds) {
                        Set<String> workerNodes = runningDeployModelTasks.computeIfAbsent(taskId, it -> new HashSet<>());
                        workerNodes.add(nodeId);
                    }
                }
            }

            if (++runCount % ORPHANED_DEPLOY_TASK_CHECK_EVERY_N_RUNS == 0) {
                failOrphanedDeployModelTasks(runningDeployModelTasks.keySet());
            }

            Set<String> modelsToUndeploy = new HashSet<>();
            for (String modelId : expiredModelToNodes.keySet()) {
                if (modelWorkerNodes.containsKey(modelId)
                    && expiredModelToNodes.get(modelId).size() == modelWorkerNodes.get(modelId).size()) {
                    // this model has expired in all the nodes
                    modelsToUndeploy.add(modelId);
                }
            }

            for (Map.Entry<String, Set<String>> entry : modelWorkerNodes.entrySet()) {
                String modelId = entry.getKey();
                log.debug("will sync model worker nodes for model: {}: {}", modelId, entry.getValue().toArray(new String[0]));
            }
            for (Map.Entry<String, Set<String>> entry : runningDeployModelTasks.entrySet()) {
                log.debug("will sync running task: {}: {}", entry.getKey(), entry.getValue().toArray(new String[0]));
            }
            MLSyncUpInput.MLSyncUpInputBuilder inputBuilder = MLSyncUpInput
                .builder()
                .syncRunningDeployModelTasks(true)
                .runningDeployModelTasks(runningDeployModelTasks);
            if (modelWorkerNodes.isEmpty()) {
                log.debug("No deployed model found. Will clear model routing on all nodes");
                inputBuilder.clearRoutingTable(true);
            } else {
                inputBuilder.modelRoutingTable(modelWorkerNodes);
            }
            MLSyncUpInput syncUpInput = inputBuilder.build();
            MLSyncUpNodesRequest syncUpRequest = new MLSyncUpNodesRequest(allNodes, syncUpInput);
            // sync up running model/tasks on nodes
            client.execute(MLSyncUpAction.INSTANCE, syncUpRequest, ActionListener.wrap(re -> {
                log.debug("sync model routing job finished");
                if (!modelsToUndeploy.isEmpty()) {
                    // Undeploy expired models
                    undeployExpiredModels(modelsToUndeploy, modelWorkerNodes, deployingModels);
                    return;
                }
                // refresh model status
                mlIndicesHandler.initModelIndexIfAbsent(ActionListener.wrap(res -> {
                    if (!res) {
                        log.error("No response to create ML model index");
                        return;
                    }
                    refreshModelState(modelWorkerNodes, deployingModels);
                }, e -> { log.error("Failed to init model index", e); }));
            }, ex -> { log.error("Failed to sync model routing", ex); }));
        }, e -> { log.error("Failed to sync model routing", e); }));
    }

    private void undeployExpiredModels(
        Set<String> expiredModels,
        Map<String, Set<String>> modelWorkerNodes,
        Map<String, Set<String>> deployingModels
    ) {
        String[] targetNodeIds = getAllNodes(clusterService);
        log.debug("Sending requests to undeploy expired models: {}", expiredModels);
        MLUndeployModelsRequest mlUndeployModelsRequest = new MLUndeployModelsRequest(
            expiredModels.toArray(new String[expiredModels.size()]),
            targetNodeIds,
            null
        );

        client.execute(MLUndeployModelsAction.INSTANCE, mlUndeployModelsRequest, ActionListener.wrap(r -> {
            MLUndeployModelNodesResponse mlUndeployModelNodesResponse = r.getResponse();
            if (mlUndeployModelNodesResponse.failures() != null && !mlUndeployModelNodesResponse.failures().isEmpty()) {
                log.debug("Received failures in undeploying expired models", mlUndeployModelNodesResponse.failures());
            }

            mlIndicesHandler.initModelIndexIfAbsent(ActionListener.wrap(res -> {
                if (!res) {
                    log.error("No response to create ML model index");
                    return;
                }
                refreshModelState(modelWorkerNodes, deployingModels);
            }, e -> { log.error("Failed to init model index", e); }));
        }, e -> { log.error("Failed to undeploy models {}", expiredModels, e); }));
    }

    @VisibleForTesting
    void initMLConfig() {
        if (mlConfigInited || mlFeatureEnabledSetting.isMultiTenancyEnabled()) {
            return;
        }
        mlIndicesHandler.initMLConfigIndex(ActionListener.wrap(r -> {
            if (!r) {
                log.error("Failed to initialize or update ML Config index");
                return;
            }
            GetRequest getRequest = new GetRequest(ML_CONFIG_INDEX).id(MASTER_KEY);
            pluginClient.get(getRequest, ActionListener.wrap(getResponse -> {
                if (!getResponse.isExists()) {
                    IndexRequest indexRequest = new IndexRequest(ML_CONFIG_INDEX).id(MASTER_KEY);
                    final String masterKey = encryptor.generateMasterKey();
                    indexRequest.source(ImmutableMap.of(MASTER_KEY, masterKey, CREATE_TIME_FIELD, Instant.now().toEpochMilli()));
                    indexRequest.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE);
                    indexRequest.opType(DocWriteRequest.OpType.CREATE);
                    pluginClient.index(indexRequest, ActionListener.wrap(indexResponse -> {
                        log.info("ML configuration initialized successfully");
                        // as this method is not being used for multi-tenancy use case, we are setting
                        // tenant id null by default
                        encryptor.setMasterKey(null, masterKey);
                        mlConfigInited = true;
                    }, e -> { log.debug("Failed to save ML encryption master key", e); }));
                } else {
                    final String masterKey = (String) getResponse.getSourceAsMap().get(MASTER_KEY);
                    // as this method is not being used for multi-tenancy use case, we are setting
                    // tenant id null by default
                    encryptor.setMasterKey(null, masterKey);
                    mlConfigInited = true;
                    log.info("ML configuration already initialized, no action needed");
                }
            }, e -> { log.debug("Failed to get ML encryption master key", e); }));
        }, e -> { log.debug("Failed to init ML config index", e); }));
    }

    @VisibleForTesting
    void refreshModelState(Map<String, Set<String>> modelWorkerNodes, Map<String, Set<String>> deployingModels) {
        Set<String> pendingRedeploy = modelsPendingRedeploy();
        if (!updateModelStateSemaphore.tryAcquire()) {
            log.debug("Model state refresh already in progress. Skipping this cycle.");
            return;
        }
        try {
            BoolQueryBuilder queryBuilder = new BoolQueryBuilder();
            queryBuilder
                .filter(
                    new TermsQueryBuilder(
                        MLModel.MODEL_STATE_FIELD,
                        Arrays
                            .asList(
                                MLModelState.LOADING.name(),
                                MLModelState.PARTIALLY_LOADED.name(),
                                MLModelState.LOADED.name(),
                                MLModelState.LOAD_FAILED.name(),
                                MLModelState.DEPLOYING.name(),
                                MLModelState.PARTIALLY_DEPLOYED.name(),
                                MLModelState.DEPLOYED.name(),
                                MLModelState.DEPLOY_FAILED.name()
                            )
                    )
                );
            SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
            sourceBuilder.query(queryBuilder);
            sourceBuilder.size(10_000);
            sourceBuilder
                .fetchSource(
                    new String[] {
                        CommonValue.TENANT_ID_FIELD,
                        MLModel.MODEL_STATE_FIELD,
                        MLModel.ALGORITHM_FIELD,
                        MLModel.DEPLOY_TO_ALL_NODES_FIELD,
                        MLModel.PLANNING_WORKER_NODES_FIELD,
                        MLModel.PLANNING_WORKER_NODE_COUNT_FIELD,
                        MLModel.LAST_UPDATED_TIME_FIELD,
                        MLModel.CURRENT_WORKER_NODE_COUNT_FIELD },
                    null
                );
            SearchDataObjectRequest searchRequest = SearchDataObjectRequest
                .builder()
                .indices(ML_MODEL_INDEX)
                .searchSourceBuilder(sourceBuilder)
                .build();
            sdkClient.searchDataObjectAsync(searchRequest).whenComplete((r, throwable) -> {
                if (throwable == null) {
                    try {
                        SearchResponse res = r.searchResponse();
                        // Parsing failure would cause NPE on next line
                        SearchHit[] hits = res.getHits().getHits();
                        Map<String, String> tenantIds = new HashMap<>();
                        Map<String, MLModelState> newModelStates = new HashMap<>();
                        Map<String, List<String>> newPlanningWorkerNodes = new HashMap<>();
                        for (SearchHit hit : hits) {
                            String modelId = hit.getId();
                            try {
                                Map<String, Object> sourceAsMap = hit.getSourceAsMap();
                                if (sourceAsMap.containsKey(CommonValue.TENANT_ID_FIELD)) {
                                    tenantIds.put(modelId, (String) sourceAsMap.get(CommonValue.TENANT_ID_FIELD));
                                }
                                FunctionName functionName = FunctionName.from((String) sourceAsMap.get(MLModel.ALGORITHM_FIELD));
                                MLModelState state = MLModelState.from((String) sourceAsMap.get(MLModel.MODEL_STATE_FIELD));
                                Long lastUpdateTime = parseLastUpdateTime(modelId, sourceAsMap.get(MLModel.LAST_UPDATED_TIME_FIELD));
                                int planningWorkerNodeCount = parseIntOrDefault(
                                    modelId,
                                    sourceAsMap.get(MLModel.PLANNING_WORKER_NODE_COUNT_FIELD),
                                    0
                                );
                                int currentWorkerNodeCountInIndex = parseIntOrDefault(
                                    modelId,
                                    sourceAsMap.get(MLModel.CURRENT_WORKER_NODE_COUNT_FIELD),
                                    0
                                );
                                boolean deployToAllNodes = sourceAsMap.containsKey(MLModel.DEPLOY_TO_ALL_NODES_FIELD)
                                    && (boolean) sourceAsMap.get(MLModel.DEPLOY_TO_ALL_NODES_FIELD);
                                List<String> planningWorkNodes = sourceAsMap.containsKey(MLModel.PLANNING_WORKER_NODES_FIELD)
                                    ? (List<String>) sourceAsMap.get(MLModel.PLANNING_WORKER_NODES_FIELD)
                                    : new ArrayList<>();
                                if (deployToAllNodes) {
                                    DiscoveryNode[] eligibleNodes = nodeHelper.getEligibleNodes(functionName);
                                    planningWorkerNodeCount = eligibleNodes.length;
                                    List<String> eligibleNodeIds = Arrays
                                        .stream(eligibleNodes)
                                        .map(DiscoveryNode::getId)
                                        .collect(Collectors.toList());
                                    if (eligibleNodeIds.size() != planningWorkNodes.size()
                                        || !eligibleNodeIds.containsAll(planningWorkNodes)) {
                                        newPlanningWorkerNodes.put(modelId, eligibleNodeIds);
                                    }
                                }
                                MLModelState mlModelState = getNewModelState(
                                    deployingModels,
                                    modelWorkerNodes,
                                    modelId,
                                    state,
                                    lastUpdateTime,
                                    planningWorkerNodeCount,
                                    currentWorkerNodeCountInIndex,
                                    pendingRedeploy
                                );
                                if (mlModelState != null) {
                                    newModelStates.put(modelId, mlModelState);
                                }
                            } catch (Exception e) {
                                // Skip this model only. A single unparseable document must not prevent the
                                // remaining models in this batch from being refreshed.
                                log.error("Failed to parse model [{}] while refreshing model state, skipping it", modelId, e);
                            }
                        }
                        bulkUpdateModelState(modelWorkerNodes, newModelStates, newPlanningWorkerNodes, tenantIds);
                    } catch (Exception e) {
                        log.error("Failed to parse model search response", e);
                        updateModelStateSemaphore.release();
                    }
                } else {
                    Exception e = SdkClientUtils.unwrapAndConvertToException(throwable, OpenSearchStatusException.class);
                    updateModelStateSemaphore.release();
                    log.error("Failed to search models", e);
                }
            });
        } catch (Exception e) {
            updateModelStateSemaphore.release();
            log.error("Failed to refresh model state", e);
        }
    }

    private Set<String> modelsPendingRedeploy() {
        try {
            Set<String> pending = modelsPendingRedeploy.get();
            return pending == null ? Set.of() : pending;
        } catch (Exception e) {
            log.debug("Failed to read the models queued for auto redeploy", e);
            return Set.of();
        }
    }

    private MLModelState getNewModelState(
        Map<String, Set<String>> deployingModels,
        Map<String, Set<String>> modelWorkerNodes,
        String modelId,
        MLModelState state,
        Long lastUpdateTime,
        int planningWorkerNodeCount,
        int currentWorkerNodeCountInIndex,
        Set<String> pendingRedeploy
    ) {
        Set<String> deployModelTaskNodes = deployingModels.get(modelId);
        if (deployModelTaskNodes != null && !deployModelTaskNodes.isEmpty()) {
            // While some node/nodes are still running a deploy task for the model, the model is DEPLOYING whatever its
            // current state. The grace time and worker node checks below must not apply, as a deploy can outlast the
            // grace time without refreshing the model's last update time.
            return state == MLModelState.DEPLOYING ? null : MLModelState.DEPLOYING;
        }
        int currentWorkerNodeCount = modelWorkerNodes.containsKey(modelId) ? modelWorkerNodes.get(modelId).size() : 0;
        long now = Instant.now().toEpochMilli();
        // The grace window is bounded on both sides. A far-future last update time must expire so the
        // model can be reconciled out of DEPLOYING, while a small forward skew is tolerated: the
        // timestamp is written by the deploying node but compared against the cluster manager's clock.
        boolean withinDeployGracePeriod = state == MLModelState.DEPLOYING
            && lastUpdateTime != null
            && lastUpdateTime < now + DEPLOY_MODEL_TASK_GRACE_TIME_IN_MS
            && lastUpdateTime + DEPLOY_MODEL_TASK_GRACE_TIME_IN_MS > now;
        if (currentWorkerNodeCount == 0
            && state != MLModelState.DEPLOY_FAILED
            && !withinDeployGracePeriod
            && !pendingRedeploy.contains(modelId)) {
            // If model not deployed to any node and no node is deploying the model, then set model state as DEPLOY_FAILED
            return MLModelState.DEPLOY_FAILED;
        }
        if (currentWorkerNodeCount > 0) {
            if (currentWorkerNodeCount < planningWorkerNodeCount
                && (state != MLModelState.PARTIALLY_DEPLOYED || currentWorkerNodeCountInIndex != currentWorkerNodeCount)) {
                // If model deployed to some node/nodes, but not deployed to all nodes planned by user,
                // then set model state as PARTIALLY_DEPLOYED.
                return MLModelState.PARTIALLY_DEPLOYED;
            } else if (planningWorkerNodeCount > 0 && currentWorkerNodeCount >= planningWorkerNodeCount && state != MLModelState.DEPLOYED) {
                if (currentWorkerNodeCount > planningWorkerNodeCount) {
                    // This case should not happen that model deployed to more nodes than planned. So log this as warning if
                    // it happens.
                    log
                        .warn(
                            "Model {} deployed on more nodes [{}] than planning worker node [{}]",
                            modelId,
                            currentWorkerNodeCount,
                            planningWorkerNodeCount
                        );
                }

                // If model deployed to all nodes planned by user, then set model state as DEPLOYED.
                return MLModelState.DEPLOYED;
            }
        }
        return null;
    }

    /**
     * Reads {@code last_updated_time} from a model document.
     *
     * The field is mapped as {@code "type": "date", "format": "strict_date_time||epoch_millis"}, so a
     * document may legitimately carry either epoch millis or an ISO-8601 string. Returns null when the
     * value is absent or cannot be interpreted, which callers treat as "unknown".
     */
    private static Long parseLastUpdateTime(String modelId, Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        if (raw instanceof String) {
            String value = (String) raw;
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ignored) {
                try {
                    // OffsetDateTime rather than Instant: strict_date_time permits a numeric offset
                    // (for example 2020-01-01T00:00:00.000+05:30), which Instant.parse rejects on JDK 11.
                    return OffsetDateTime.parse(value).toInstant().toEpochMilli();
                } catch (DateTimeParseException ignored2) {
                    // fall through to the warning below
                }
            }
        }
        log.warn("Ignoring unparseable {} [{}] on model [{}]", MLModel.LAST_UPDATED_TIME_FIELD, raw, modelId);
        return null;
    }

    /**
     * Reads an integer counter. These fields are mapped as {@code integer}, so a non-numeric value is
     * malformed rather than an alternate representation, and is reported before falling back.
     */
    private static int parseIntOrDefault(String modelId, Object raw, int defaultValue) {
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        if (raw != null) {
            log.warn("Ignoring non-numeric worker node count [{}] on model [{}]", raw, modelId);
        }
        return defaultValue;
    }

    /**
     * A deploy task's progress lives only in the memory of its coordinating node, and the task timeout only applies to
     * tasks still in some live node's memory. When the coordinating node leaves the cluster (cluster manager replaced
     * in a blue/green, node crash), its tasks stay CREATED/RUNNING in the task index forever. Mark such tasks FAILED
     * once no node is working on them any more and they are well past the task timeout.
     *
     * @param liveDeployTaskIds deploy tasks some node reported as running in this sync up round
     */
    @VisibleForTesting
    void failOrphanedDeployModelTasks(Set<String> liveDeployTaskIds) {
        try {
            searchAndFailOrphanedDeployModelTasks(liveDeployTaskIds);
        } catch (Exception e) {
            // best effort; never let this break the sync up job
            log.debug("Failed to check for orphaned deploy model tasks", e);
        }
    }

    private void searchAndFailOrphanedDeployModelTasks(Set<String> liveDeployTaskIds) {
        if (mlFeatureEnabledSetting.isMultiTenancyEnabled() || !clusterService.state().metadata().hasIndex(ML_TASK_INDEX)) {
            return;
        }
        long taskTimeoutMs = clusterService.getClusterSettings().get(ML_COMMONS_ML_TASK_TIMEOUT_IN_SECONDS) * 1000L;
        // twice the timeout: a live coordinating node times out its own tasks after one timeout, so only orphans remain
        long olderThan = Instant.now().toEpochMilli() - 2 * taskTimeoutMs;
        BoolQueryBuilder query = new BoolQueryBuilder()
            .filter(new TermsQueryBuilder(MLTask.TASK_TYPE_FIELD, MLTaskType.DEPLOY_MODEL.name()))
            .filter(new TermsQueryBuilder(MLTask.STATE_FIELD, MLTaskState.CREATED.name(), MLTaskState.RUNNING.name()))
            .filter(new RangeQueryBuilder(MLTask.LAST_UPDATE_TIME_FIELD).lt(olderThan));
        SearchRequest searchRequest = new SearchRequest(ML_TASK_INDEX)
            .source(new SearchSourceBuilder().query(query).size(100).fetchSource(false).seqNoAndPrimaryTerm(true));
        pluginClient.search(searchRequest, ActionListener.wrap(response -> {
            for (SearchHit hit : response.getHits().getHits()) {
                String taskId = hit.getId();
                if (liveDeployTaskIds.contains(taskId)) {
                    continue;
                }
                log.warn("Marking orphaned deploy model task {} as FAILED", taskId);
                UpdateRequest updateRequest = new UpdateRequest(ML_TASK_INDEX, taskId)
                    .doc(
                        ImmutableMap
                            .of(
                                MLTask.STATE_FIELD,
                                MLTaskState.FAILED.name(),
                                MLTask.ERROR_FIELD,
                                ORPHANED_DEPLOY_TASK_ERROR,
                                MLTask.LAST_UPDATE_TIME_FIELD,
                                Instant.now().toEpochMilli()
                            )
                    );
                if (hit.getSeqNo() >= 0 && hit.getPrimaryTerm() > 0) {
                    // only if the task is unchanged since the search: it may have just completed
                    updateRequest.setIfSeqNo(hit.getSeqNo()).setIfPrimaryTerm(hit.getPrimaryTerm());
                }
                pluginClient.update(updateRequest, ActionListener.wrap(r -> {}, e -> {
                    if (ExceptionsHelper.unwrapCause(e) instanceof VersionConflictEngineException) {
                        log.debug("Deploy model task {} changed since it was found orphaned, leaving it", taskId);
                    } else {
                        log.warn("Failed to mark orphaned deploy model task {} as FAILED", taskId, e);
                    }
                }));
            }
        }, e -> log.debug("Failed to search for orphaned deploy model tasks", e)));
    }

    private void bulkUpdateModelState(
        Map<String, Set<String>> modelWorkerNodes,
        Map<String, MLModelState> newModelStates,
        Map<String, List<String>> newPlanningWorkNodes,
        Map<String, String> tenantIds
    ) {
        Set<String> updatedModelIds = new HashSet<>();
        updatedModelIds.addAll(newModelStates.keySet());
        updatedModelIds.addAll(newPlanningWorkNodes.keySet());

        if (!updatedModelIds.isEmpty()) {
            BulkDataObjectRequest bulkUpdateRequest = BulkDataObjectRequest.builder().globalIndex(ML_MODEL_INDEX).build();
            for (String modelId : updatedModelIds) {
                Instant now = Instant.now();
                Map<String, Object> updateDocument = new HashMap<>();
                if (newModelStates.containsKey(modelId)) {
                    updateDocument.put(MLModel.MODEL_STATE_FIELD, newModelStates.get(modelId).name());
                }
                if (newPlanningWorkNodes.containsKey(modelId)) {
                    updateDocument.put(MLModel.PLANNING_WORKER_NODES_FIELD, newPlanningWorkNodes.get(modelId));
                    updateDocument.put(MLModel.PLANNING_WORKER_NODE_COUNT_FIELD, newPlanningWorkNodes.get(modelId).size());
                }
                updateDocument.put(MLModel.LAST_UPDATED_TIME_FIELD, now.toEpochMilli());
                Set<String> workerNodes = modelWorkerNodes.get(modelId);
                int currentWorkNodeCount = workerNodes == null ? 0 : workerNodes.size();
                updateDocument.put(MLModel.CURRENT_WORKER_NODE_COUNT_FIELD, currentWorkNodeCount);
                UpdateDataObjectRequest updateRequest = UpdateDataObjectRequest
                    .builder()
                    .tenantId(tenantIds.get(modelId))
                    .id(modelId)
                    .dataObject(updateDocument)
                    .build();
                bulkUpdateRequest.add(updateRequest);
            }
            bulkUpdateRequest.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE);
            log.info("Refresh model state: {}", newModelStates);
            sdkClient.bulkDataObjectAsync(bulkUpdateRequest).whenComplete((r, throwable) -> {
                updateModelStateSemaphore.release();
                if (throwable != null) {
                    Exception e = SdkClientUtils.unwrapAndConvertToException(throwable, OpenSearchStatusException.class);
                    log.error("Failed to bulk update model state", e);
                } else {
                    log.debug("Refresh model state successfully");
                }
            });
        } else {
            updateModelStateSemaphore.release();
        }
    }
}
