/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.helper;

import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.EMBEDDING_MODEL_NOT_FOUND_ERROR;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.EMBEDDING_MODEL_TYPE_MISMATCH_ERROR;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.LLM_ID_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.LLM_MODEL_NOT_FOUND_ERROR;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.LLM_MODEL_NOT_REMOTE_ERROR;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.opensearch.OpenSearchStatusException;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.exception.MLResourceNotFoundException;
import org.opensearch.ml.common.memorycontainer.MemoryConfiguration;
import org.opensearch.ml.common.memorycontainer.MemoryStrategy;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.prediction.MLPredictionTaskAction;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.transport.client.Client;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.log4j.Log4j2;

/**
 * Helper class for validating ML models used in memory containers.
 * Provides reusable validation logic for LLM and embedding models.
 */
@Log4j2
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MemoryContainerModelValidator {

    /**
     * Validates that the LLM model exists and is of REMOTE type.
     *
     * @param llmId         The LLM model ID to validate
     * @param modelManager  The ML model manager
     * @param client        The OpenSearch client
     * @param listener      Action listener that receives true on success, or error on failure
     */
    public static void validateLlmModel(String llmId, MLModelManager modelManager, Client client, ActionListener<Boolean> listener) {
        if (llmId == null) {
            listener.onResponse(true);
            return;
        }

        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<MLModel> wrappedListener = ActionListener.runBefore(ActionListener.wrap(llmModel -> {
                if (llmModel.getAlgorithm() != FunctionName.REMOTE) {
                    listener.onFailure(new IllegalArgumentException(String.format(LLM_MODEL_NOT_REMOTE_ERROR, llmModel.getAlgorithm())));
                    return;
                }
                listener.onResponse(true);
            }, e -> {
                log.error("Failed to get LLM model: {}", llmId, e);
                listener.onFailure(new IllegalArgumentException(String.format(LLM_MODEL_NOT_FOUND_ERROR, llmId)));
            }), context::restore);

            modelManager.getModel(llmId, wrappedListener);
        }
    }

    /**
     * Validates that the embedding model exists and its type matches the expected type.
     *
     * @param embeddingModelId  The embedding model ID to validate
     * @param expectedType      The expected FunctionName type (TEXT_EMBEDDING or SPARSE_ENCODING)
     * @param modelManager      The ML model manager
     * @param client            The OpenSearch client
     * @param listener          Action listener that receives true on success, or error on failure
     */
    public static void validateEmbeddingModel(
        String embeddingModelId,
        FunctionName expectedType,
        MLModelManager modelManager,
        Client client,
        ActionListener<Boolean> listener
    ) {
        if (embeddingModelId == null) {
            listener.onResponse(true);
            return;
        }

        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<MLModel> wrappedListener = ActionListener.runBefore(ActionListener.wrap(embeddingModel -> {
                FunctionName modelAlgorithm = embeddingModel.getAlgorithm();

                // Model must be either the expected type or REMOTE
                if (modelAlgorithm != expectedType && modelAlgorithm != FunctionName.REMOTE) {
                    listener
                        .onFailure(
                            new IllegalArgumentException(String.format(EMBEDDING_MODEL_TYPE_MISMATCH_ERROR, expectedType, modelAlgorithm))
                        );
                    return;
                }

                listener.onResponse(true);
            }, e -> {
                log.error("Failed to get embedding model: {}", embeddingModelId, e);
                listener.onFailure(new IllegalArgumentException(String.format(EMBEDDING_MODEL_NOT_FOUND_ERROR, embeddingModelId)));
            }), context::restore);

            modelManager.getModel(embeddingModelId, wrappedListener);
        }
    }

    /** Validates each LLM ID with {@link #validateLlmModel}, in order. */
    public static void validateLlmModels(
        List<String> llmIds,
        MLModelManager modelManager,
        Client client,
        ActionListener<Boolean> listener
    ) {
        Iterator<String> ids = llmIds.iterator();
        if (!ids.hasNext()) {
            listener.onResponse(true);
            return;
        }
        String id = ids.next();
        List<String> rest = new ArrayList<>();
        ids.forEachRemaining(rest::add);
        validateLlmModel(
            id,
            modelManager,
            client,
            ActionListener.wrap(ok -> validateLlmModels(rest, modelManager, client, listener), listener::onFailure)
        );
    }

    /**
     * Rejects ingest and search pipeline settings in a container's {@code index_settings}. The plugin writes to
     * and searches memory indices with its own privileges, so a caller-chosen pipeline would run its processors
     * (and any model they name) as the plugin.
     */
    public static void validateIndexSettings(MemoryConfiguration config) {
        if (config == null || config.getIndexSettings() == null) {
            return;
        }
        for (Map.Entry<String, Map<String, Object>> entry : config.getIndexSettings().entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            for (String key : Settings.builder().loadFromMap(entry.getValue()).build().keySet()) {
                if (key.endsWith("default_pipeline") || key.endsWith("final_pipeline")) {
                    throw new IllegalArgumentException(
                        "Index setting [" + key + "] is not supported in memory container index_settings for [" + entry.getKey() + "]"
                    );
                }
            }
        }
    }

    /**
     * Returns every model a memory configuration names: the container LLM, the embedding model, and each
     * strategy's {@code strategy_config.llm_id} override (which replaces the container LLM for that strategy).
     */
    public static List<String> modelIds(MemoryConfiguration config) {
        List<String> ids = new ArrayList<>();
        if (config == null) {
            return ids;
        }
        addIfPresent(ids, config.getLlmId());
        addIfPresent(ids, config.getEmbeddingModelId());
        addIfPresent(ids, strategyLlmIds(config.getStrategies()));
        return ids;
    }

    /**
     * Returns the models an update sets that the caller has not been checked for in that role. LLMs (container
     * and strategy overrides) already on the container are skipped, so resending the current config keeps
     * working. The embedding model is compared by role: it runs with plugin privileges as soon as it is set, so
     * moving a model that is already the container's LLM into the embedding role is checked.
     */
    public static List<String> newModelIds(MemoryConfiguration current, MemoryConfiguration update) {
        List<String> ids = new ArrayList<>();
        if (update == null) {
            return ids;
        }
        List<String> currentLlms = new ArrayList<>();
        if (current != null) {
            addIfPresent(currentLlms, current.getLlmId());
            addIfPresent(currentLlms, strategyLlmIds(current.getStrategies()));
        }
        List<String> updateLlms = new ArrayList<>();
        addIfPresent(updateLlms, update.getLlmId());
        addIfPresent(updateLlms, strategyLlmIds(update.getStrategies()));
        updateLlms.removeAll(currentLlms);
        addIfPresent(ids, updateLlms);
        String embedding = update.getEmbeddingModelId();
        if (embedding != null && !embedding.isBlank() && (current == null || !embedding.equals(current.getEmbeddingModelId()))) {
            addIfPresent(ids, embedding);
        }
        return ids;
    }

    /** Returns the non-blank {@code strategy_config.llm_id} overrides of the given strategies. */
    public static List<String> strategyLlmIds(List<MemoryStrategy> strategies) {
        List<String> ids = new ArrayList<>();
        if (strategies == null) {
            return ids;
        }
        for (MemoryStrategy strategy : strategies) {
            if (strategy != null && strategy.getStrategyConfig() != null) {
                Object llmId = strategy.getStrategyConfig().get(LLM_ID_FIELD);
                if (llmId != null && !llmId.toString().isBlank()) {
                    ids.add(llmId.toString());
                }
            }
        }
        return ids;
    }

    private static void addIfPresent(List<String> ids, Object id) {
        if (id instanceof List<?> list) {
            for (Object item : list) {
                addIfPresent(ids, item);
            }
        } else if (id != null && !id.toString().isBlank() && !ids.contains(id.toString())) {
            ids.add(id.toString());
        }
    }

    /**
     * Checks that the caller may run each model a memory container is configured with. The plugin runs a
     * container's embedding model with its own privileges (ingest pipeline and neural queries on system memory
     * indices) for anyone who can use the container, so a caller must not be able to attach a model they could
     * not run through the predict API. The LLMs are checked too, so a container cannot name a model its users
     * would be refused at use time. The check matches predict: a model from another tenant is refused, a hidden
     * model is allowed, and a visible model needs access to its model group.
     *
     * @param modelIds the models to check; null and blank entries are skipped
     * @param listener receives true when every model is allowed, or a 403 / 404 / not-found failure
     */
    public static void validateModelAccess(
        List<String> modelIds,
        User user,
        String tenantId,
        MLModelManager modelManager,
        ModelAccessControlHelper modelAccessControlHelper,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        Client client,
        SdkClient sdkClient,
        ActionListener<Boolean> listener
    ) {
        // Captured once so every model's access decision runs in the caller's context, whatever context an
        // earlier check's callback left behind.
        ThreadContext.StoredContext callerContext = client.threadPool().getThreadContext().newStoredContext(false);
        List<String> ids = new ArrayList<>();
        addIfPresent(ids, modelIds);
        validateModelAccess(
            ids.iterator(),
            user,
            tenantId,
            modelManager,
            modelAccessControlHelper,
            mlFeatureEnabledSetting,
            client,
            sdkClient,
            callerContext,
            listener
        );
    }

    private static void validateModelAccess(
        Iterator<String> modelIds,
        User user,
        String tenantId,
        MLModelManager modelManager,
        ModelAccessControlHelper modelAccessControlHelper,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        Client client,
        SdkClient sdkClient,
        ThreadContext.StoredContext callerContext,
        ActionListener<Boolean> listener
    ) {
        if (!modelIds.hasNext()) {
            listener.onResponse(true);
            return;
        }
        final String id = modelIds.next();
        ActionListener<Boolean> next = ActionListener.wrap(allowed -> {
            callerContext.restore();
            if (!allowed) {
                listener.onFailure(accessDenied(id, null));
                return;
            }
            validateModelAccess(
                modelIds,
                user,
                tenantId,
                modelManager,
                modelAccessControlHelper,
                mlFeatureEnabledSetting,
                client,
                sdkClient,
                callerContext,
                listener
            );
        }, e -> {
            callerContext.restore();
            listener.onFailure(mapAccessFailure(id, e));
        });

        try (ThreadContext.StoredContext ignored = client.threadPool().getThreadContext().stashContext()) {
            // The model is read with plugin privileges; the access decision below runs in the caller's context.
            ActionListener<MLModel> modelListener = ActionListener.wrap(model -> {
                callerContext.restore();
                if (!TenantAwareHelper.validateTenantResource(mlFeatureEnabledSetting, tenantId, model.getTenantId(), listener)) {
                    return;
                }
                if (Boolean.TRUE.equals(model.getIsHidden())) {
                    next.onResponse(true);
                    return;
                }
                modelAccessControlHelper
                    .validateModelGroupAccess(
                        user,
                        mlFeatureEnabledSetting,
                        tenantId,
                        model.getModelGroupId(),
                        MLPredictionTaskAction.NAME,
                        client,
                        sdkClient,
                        next
                    );
            }, e -> {
                callerContext.restore();
                log.error("Failed to get model for access check: {}", id, e);
                listener.onFailure(mapModelLookupFailure(id, e));
            });
            modelManager.getModel(id, tenantId, modelListener);
        }
    }

    private static OpenSearchStatusException accessDenied(String modelId, Exception cause) {
        return new OpenSearchStatusException(
            "User doesn't have privilege to use model [" + modelId + "] in a memory container",
            RestStatus.FORBIDDEN,
            cause
        );
    }

    /** Maps a model group check failure the way predict does: a missing group is 404, anything else 403. */
    private static Exception mapAccessFailure(String modelId, Exception e) {
        if (e instanceof OpenSearchStatusException) {
            return e;
        }
        if (e instanceof MLResourceNotFoundException) {
            return new OpenSearchStatusException(e.getMessage(), RestStatus.NOT_FOUND, e);
        }
        return accessDenied(modelId, e);
    }

    /** A model that does not exist is a bad request; a failure to read it keeps its own status. */
    private static Exception mapModelLookupFailure(String modelId, Exception e) {
        if (e instanceof OpenSearchStatusException status && status.status() != RestStatus.NOT_FOUND) {
            return e;
        }
        return new IllegalArgumentException("Model not found: " + modelId, e);
    }
}
