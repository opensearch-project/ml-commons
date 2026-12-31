/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.helper;

import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.MEMORY_EMBEDDING_FIELD;
import static org.opensearch.ml.common.memorycontainer.MemoryContainerConstants.MEMORY_FIELD;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.opensearch.ExceptionsHelper;
import org.opensearch.action.admin.indices.exists.indices.IndicesExistsRequest;
import org.opensearch.action.ingest.GetPipelineRequest;
import org.opensearch.action.ingest.PutPipelineRequest;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.memorycontainer.MemoryConfiguration;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.transport.client.Client;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.log4j.Log4j2;

/**
 * Helper class for creating and managing ingest pipelines for memory containers.
 * Provides reusable pipeline creation logic for long-term memory indices.
 */
@Log4j2
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MemoryContainerPipelineHelper {

    /**
     * Runs {@code action} in the context that owns the container's indices. A system-index container's indices
     * and embedding pipeline are managed by the plugin, so the action runs as the plugin and the caller's context
     * is restored before {@code listener} is called. A container on user indices runs the action as the caller.
     */
    static <T> void runInMemoryIndexContext(
        MemoryConfiguration config,
        Client client,
        ActionListener<T> listener,
        Consumer<ActionListener<T>> action
    ) {
        if (!config.isUseSystemIndex()) {
            action.accept(listener);
            return;
        }
        try (ThreadContext.StoredContext callerContext = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<T> restoring = ActionListener.runBefore(listener, callerContext::restore);
            try {
                action.accept(restoring);
            } catch (Exception e) {
                restoring.onFailure(e);
            }
        }
    }

    /**
     * Returns the failure to report to the caller: client errors (such as a permission error when the container
     * uses the caller's own indices) keep their status, anything else becomes a generic internal error.
     */
    static Exception callerFacingFailure(Exception e) {
        RestStatus status = ExceptionsHelper.status(e);
        if (status.getStatus() >= 400 && status.getStatus() < 500) {
            return e;
        }
        return new org.opensearch.OpenSearchStatusException("Internal server error", RestStatus.INTERNAL_SERVER_ERROR);
    }

    /** The processors of the embedding pipeline memory containers create for {@code config}. */
    static List<Object> expectedProcessors(MemoryConfiguration config) {
        String processorName = config.getEmbeddingModelType() == FunctionName.TEXT_EMBEDDING ? "text_embedding" : "sparse_encoding";
        return List
            .of(
                Map
                    .of(
                        processorName,
                        Map.of("model_id", config.getEmbeddingModelId(), "field_map", Map.of(MEMORY_FIELD, MEMORY_EMBEDDING_FIELD))
                    )
            );
    }

    private static final java.util.Set<String> ALLOWED_PIPELINE_KEYS = java.util.Set.of("description", "version", "processors");

    /**
     * Processor options an existing pipeline may carry. Core and neural-search reject unknown options when the
     * pipeline is stored, so this lists everything else that can appear; none of these runs a script, another
     * processor or another model. {@code if} and {@code on_failure} run something else, and {@code ignore_failure}
     * changes what a write does, so they are left out, as is any option added later until it has been reviewed.
     */
    private static final java.util.Set<String> ALLOWED_PROCESSOR_OPTIONS = java.util.Set
        .of("model_id", "field_map", "tag", "description", "batch_size", "skip_existing", "prune_type", "prune_ratio");

    /**
     * Returns whether an existing pipeline is the one memory containers create for {@code config}: a single
     * processor of the expected type with the configured {@code model_id} and {@code field_map}, and only options from
     * {@link #ALLOWED_PROCESSOR_OPTIONS}. The other options are not compared, so a pipeline created by an earlier or
     * later release still matches when the definition memory containers create gains or drops one of them. For a
     * system-index container the pipeline runs as the plugin on every write.
     */
    public static boolean matchesExpectedPipeline(Map<String, Object> pipelineSource, MemoryConfiguration config) {
        if (pipelineSource == null || !ALLOWED_PIPELINE_KEYS.containsAll(pipelineSource.keySet())) {
            return false;
        }
        if (!(pipelineSource.get("processors") instanceof List<?> processors) || processors.size() != 1) {
            return false;
        }
        String type = config.getEmbeddingModelType() == FunctionName.TEXT_EMBEDDING ? "text_embedding" : "sparse_encoding";
        // Core builds one processor per key of a processor object, so the object must hold exactly this one.
        if (!(processors.get(0) instanceof Map<?, ?> processor) || !processor.keySet().equals(java.util.Set.of(type))) {
            return false;
        }
        if (!(processor.get(type) instanceof Map<?, ?> options) || !ALLOWED_PROCESSOR_OPTIONS.containsAll(options.keySet())) {
            return false;
        }
        return config.getEmbeddingModelId().equals(options.get("model_id"))
            && Map.of(MEMORY_FIELD, MEMORY_EMBEDDING_FIELD).equals(options.get("field_map"));
    }

    static IllegalArgumentException pipelineMismatch(String pipelineName) {
        return new IllegalArgumentException(
            "Cannot create memory container: Ingest pipeline '"
                + pipelineName
                + "' exists but does not match the pipeline memory containers create for this configuration. "
                + "Please use a different index_prefix to create your memory container."
        );
    }

    /**
     * Creates an ingest pipeline and long-term memory index.
     * <p>
     * If embedding is configured, creates a text embedding pipeline first,
     * then creates the long-term index with the pipeline attached.
     * If no embedding is configured, creates the index without a pipeline.
     *
     * @param indexName       The long-term memory index name
     * @param config          The memory configuration
     * @param indicesHandler  The ML indices handler
     * @param client          The OpenSearch client
     * @param listener        Action listener that receives true on success, or error on failure
     */
    public static void createLongTermMemoryIngestPipeline(
        String indexName,
        MemoryConfiguration config,
        MLIndicesHandler indicesHandler,
        Client client,
        ActionListener<Boolean> listener
    ) {
        try {
            if (config.getEmbeddingModelType() != null) {
                String pipelineName = indexName + "-embedding";

                MemoryContainerPipelineHelper.<Boolean>runInMemoryIndexContext(config, client, ActionListener.<Boolean>wrap(success -> {
                    log.info("Successfully created text embedding pipeline: {}", pipelineName);
                    indicesHandler.createLongTermMemoryIndex(pipelineName, indexName, config, listener);
                }, e -> {
                    log.error("Failed to create text embedding pipeline '{}'", pipelineName, e);
                    listener.onFailure(callerFacingFailure(e));
                }), l -> createTextEmbeddingPipeline(pipelineName, indexName, config, client, l));
            } else {
                indicesHandler.createLongTermMemoryIndex(null, indexName, config, listener);
            }
        } catch (Exception e) {
            log.error("Failed to create text embedding pipeline for long term memory index: {}", indexName, e);
            listener
                .onFailure(
                    new org.opensearch.OpenSearchStatusException(
                        "Internal server error",
                        org.opensearch.core.rest.RestStatus.INTERNAL_SERVER_ERROR
                    )
                );
        }
    }

    /**
     * Creates a text embedding pipeline for memory container.
     * <p>
     * Checks if the pipeline already exists (shared index scenario) and skips creation if it does.
     * Otherwise, creates a new pipeline with the appropriate embedding processor.
     *
     * @param pipelineName  The pipeline name
     * @param config        The memory configuration
     * @param client        The OpenSearch client
     * @param listener      Action listener that receives true on success, or error on failure
     */
    public static void createTextEmbeddingPipeline(
        String pipelineName,
        MemoryConfiguration config,
        Client client,
        ActionListener<Boolean> listener
    ) {
        createTextEmbeddingPipeline(pipelineName, config.getLongMemoryIndexName(), config, client, listener);
    }

    /** As above, where {@code indexName} is the long-term index the pipeline is created for. */
    static void createTextEmbeddingPipeline(
        String pipelineName,
        String indexName,
        MemoryConfiguration config,
        Client client,
        ActionListener<Boolean> listener
    ) {
        // Check if pipeline already exists (shared index scenario)
        client.admin().cluster().getPipeline(new GetPipelineRequest(pipelineName), ActionListener.wrap(response -> {
            if (!response.pipelines().isEmpty()) {
                // A system-index container's pipeline belongs to the plugin and runs as the plugin, so it must be
                // exactly ours. If no index uses it yet (left by a deleted container, or created by someone else),
                // replace it. If the index exists, another request created it since validation, so leave the
                // pipeline that index was created with and reject this configuration.
                if (config.isUseSystemIndex() && !matchesExpectedPipeline(response.pipelines().get(0).getConfigAsMap(), config)) {
                    try {
                        client.admin().indices().exists(new IndicesExistsRequest(indexName), ActionListener.wrap(exists -> {
                            if (exists.isExists()) {
                                log.error("Pipeline '{}' does not match and index '{}' already uses it", pipelineName, indexName);
                                listener.onFailure(pipelineMismatch(pipelineName));
                            } else {
                                log
                                    .warn(
                                        "Pipeline '{}' exists with a different definition and no index uses it, replacing it",
                                        pipelineName
                                    );
                                createPipelineSafely(pipelineName, config, client, listener);
                            }
                        }, listener::onFailure));
                    } catch (Exception e) {
                        // Report it here: the outer failure handler would create the pipeline without these checks.
                        listener.onFailure(e);
                    }
                    return;
                }
                log.info("Pipeline '{}' already exists (shared index scenario), skipping creation", pipelineName);
                listener.onResponse(true);
                return;
            }

            // Pipeline doesn't exist - create it
            try {
                createPipelineInternal(pipelineName, config, client, listener);
            } catch (IOException e) {
                log.error("Failed to build pipeline configuration for '{}'", pipelineName, e);
                listener
                    .onFailure(
                        new org.opensearch.OpenSearchStatusException(
                            "Internal server error",
                            org.opensearch.core.rest.RestStatus.INTERNAL_SERVER_ERROR
                        )
                    );
            }
        }, error -> {
            // Pipeline doesn't exist (404 error expected) - create it
            try {
                createPipelineInternal(pipelineName, config, client, listener);
            } catch (IOException e) {
                log.error("Failed to build pipeline configuration for '{}'", pipelineName, e);
                listener
                    .onFailure(
                        new org.opensearch.OpenSearchStatusException(
                            "Internal server error",
                            org.opensearch.core.rest.RestStatus.INTERNAL_SERVER_ERROR
                        )
                    );
            }
        }));
    }

    private static void createPipelineSafely(
        String pipelineName,
        MemoryConfiguration config,
        Client client,
        ActionListener<Boolean> listener
    ) {
        try {
            createPipelineInternal(pipelineName, config, client, listener);
        } catch (IOException e) {
            log.error("Failed to build pipeline configuration for '{}'", pipelineName, e);
            listener
                .onFailure(
                    new org.opensearch.OpenSearchStatusException(
                        "Internal server error",
                        org.opensearch.core.rest.RestStatus.INTERNAL_SERVER_ERROR
                    )
                );
        }
    }

    /**
     * Actually creates the ingest pipeline with embedding processor.
     *
     * @param pipelineName  The pipeline name
     * @param config        The memory configuration
     * @param client        The OpenSearch client
     * @param listener      Action listener that receives true on success, or error on failure
     * @throws IOException if XContentBuilder fails
     */
    private static void createPipelineInternal(
        String pipelineName,
        MemoryConfiguration config,
        Client client,
        ActionListener<Boolean> listener
    ) throws IOException {
        XContentBuilder builder = XContentFactory
            .jsonBuilder()
            .map(Map.of("description", "Agentic Memory Text embedding pipeline", "processors", expectedProcessors(config)));

        PutPipelineRequest putRequest = new PutPipelineRequest(pipelineName, BytesReference.bytes(builder), XContentType.JSON);

        client.admin().cluster().putPipeline(putRequest, ActionListener.wrap(response -> {
            if (response.isAcknowledged()) {
                log.info("Successfully created pipeline: {}", pipelineName);
                listener.onResponse(true);
            } else {
                log.error("Pipeline creation not acknowledged: {}", pipelineName);
                listener
                    .onFailure(
                        new org.opensearch.OpenSearchStatusException(
                            "Internal server error",
                            org.opensearch.core.rest.RestStatus.INTERNAL_SERVER_ERROR
                        )
                    );
            }
        }, e -> {
            log.error("Failed to create pipeline '{}'", pipelineName, e);
            listener.onFailure(callerFacingFailure(e));
        }));
    }

    /**
     * Creates history index only if it's enabled in the configuration.
     * <p>
     * Checks the disableHistory flag and creates the history index if it's not disabled.
     *
     * @param config             The memory configuration
     * @param historyIndexName   The history index name
     * @param indicesHandler     The ML indices handler
     * @param listener           Action listener that receives true on success, or error on failure
     */
    public static void createHistoryIndexIfEnabled(
        MemoryConfiguration config,
        String historyIndexName,
        MLIndicesHandler indicesHandler,
        ActionListener<Boolean> listener
    ) {
        if (!config.isDisableHistory()) {
            log.debug("Creating history index: {}", historyIndexName);
            indicesHandler.createLongTermMemoryHistoryIndex(historyIndexName, config, listener);
        } else {
            log.debug("History index disabled, skipping creation");
            listener.onResponse(true);
        }
    }

}
