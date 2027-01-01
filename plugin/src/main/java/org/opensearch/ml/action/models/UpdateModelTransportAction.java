/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.models;

import static org.opensearch.ml.common.CommonValue.CREDENTIAL_FIELD;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.FunctionName.REMOTE;
import static org.opensearch.ml.common.FunctionName.TEXT_EMBEDDING;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.FailedNodeException;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.action.update.UpdateRequest;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.node.DiscoveryNode;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.Strings;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.MediaTypeRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.ToXContentObject;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.MLModelGroup;
import org.opensearch.ml.common.connector.AbstractConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.auth.AuthConfigValidator;
import org.opensearch.ml.common.connector.auth.ExtensionGrantAllowlist;
import org.opensearch.ml.common.connector.auth.TokenEndpointAllowlist;
import org.opensearch.ml.common.controller.MLRateLimiter;
import org.opensearch.ml.common.model.BaseModelConfig;
import org.opensearch.ml.common.model.MLModelConfig;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.model.MLUpdateModelAction;
import org.opensearch.ml.common.transport.model.MLUpdateModelInput;
import org.opensearch.ml.common.transport.model.MLUpdateModelRequest;
import org.opensearch.ml.common.transport.update_cache.MLUpdateModelCacheAction;
import org.opensearch.ml.common.transport.update_cache.MLUpdateModelCacheNodesRequest;
import org.opensearch.ml.common.transport.update_cache.MLUpdateModelCacheNodesResponse;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.ml.model.MLModelGroupManager;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.utils.ConnectorProtocolValidator;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.PutDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.UpdateDataObjectRequest;
import org.opensearch.remote.metadata.client.UpdateDataObjectResponse;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import com.google.common.annotations.VisibleForTesting;

import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import lombok.extern.log4j.Log4j2;

@Log4j2
@FieldDefaults(level = AccessLevel.PRIVATE)
public class UpdateModelTransportAction extends HandledTransportAction<ActionRequest, UpdateResponse> {
    final Client client;
    private final SdkClient sdkClient;
    private final MLIndicesHandler mlIndicesHandler;
    final ClusterService clusterService;
    final ModelAccessControlHelper modelAccessControlHelper;
    final ConnectorAccessControlHelper connectorAccessControlHelper;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;
    final MLModelManager mlModelManager;
    final MLModelGroupManager mlModelGroupManager;
    final MLEngine mlEngine;
    final MLIndicesHandler mlIndicesHandler;
    volatile List<String> trustedConnectorEndpointsRegex;

    @Inject
    public UpdateModelTransportAction(
        TransportService transportService,
        ActionFilters actionFilters,
        Client client,
        SdkClient sdkClient,
        ConnectorAccessControlHelper connectorAccessControlHelper,
        ModelAccessControlHelper modelAccessControlHelper,
        MLModelManager mlModelManager,
        MLModelGroupManager mlModelGroupManager,
        Settings settings,
        ClusterService clusterService,
        MLEngine mlEngine,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        MLIndicesHandler mlIndicesHandler
    ) {
        super(MLUpdateModelAction.NAME, transportService, actionFilters, MLUpdateModelRequest::new);
        this.client = client;
        this.sdkClient = sdkClient;
        this.modelAccessControlHelper = modelAccessControlHelper;
        this.connectorAccessControlHelper = connectorAccessControlHelper;
        this.mlModelManager = mlModelManager;
        this.mlModelGroupManager = mlModelGroupManager;
        this.clusterService = clusterService;
        this.mlEngine = mlEngine;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
        this.mlIndicesHandler = mlIndicesHandler;
        trustedConnectorEndpointsRegex = ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.get(settings);
        clusterService
            .getClusterSettings()
            .addSettingsUpdateConsumer(ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX, it -> trustedConnectorEndpointsRegex = it);
    }

    @Override
    protected void doExecute(Task task, ActionRequest request, ActionListener<UpdateResponse> actionListener) {
        MLUpdateModelRequest updateModelRequest = MLUpdateModelRequest.fromActionRequest(request);
        MLUpdateModelInput updateModelInput = updateModelRequest.getUpdateModelInput();
        String modelId = updateModelInput.getModelId();
        String tenantId = updateModelInput.getTenantId();
        MLModelConfig modelConfig = updateModelInput.getModelConfig();
        if (!TenantAwareHelper.validateTenantId(mlFeatureEnabledSetting, tenantId, actionListener)) {
            return;
        }
        // updatedConnector is written straight into the model's connector field, and it is wire-serialized, so a
        // transport caller can set it even though the REST layer clears it. Checked here, before the inline-connector
        // path sets it itself further down, so only a caller-supplied value is inspected.
        if (updateModelInput.getUpdatedConnector() != null
            && ConnectorProtocols.isMcpProtocol(updateModelInput.getUpdatedConnector().getProtocol())) {
            log.error("Rejected update of model {} with an MCP connector", modelId);
            actionListener
                .onFailure(new OpenSearchStatusException("Cannot update this model to use an MCP connector.", RestStatus.BAD_REQUEST));
            return;
        }
        // A caller-supplied connector is written as it is, so its auth_config gets the checks of a create. Whether it
        // keeps the model's stored declaration is checked once the model has been read.
        if (updateModelInput.getUpdatedConnector() != null) {
            Connector supplied = updateModelInput.getUpdatedConnector();
            try {
                ConnectorProtocolValidator
                    .validateAuth(
                        supplied.getProtocol(),
                        supplied.getAuthConfig(),
                        supplied.getParameters(),
                        mlFeatureEnabledSetting,
                        clusterService::state
                    );
                AuthConfigValidator
                    .validate(
                        supplied,
                        supplied.getAuthConfig(),
                        AuthConfigValidator.keysOf(supplied.getCredential()),
                        mlFeatureEnabledSetting.getTrustedOAuth2TokenEndpoints(),
                        mlFeatureEnabledSetting.getOAuth2ExtensionGrants()
                    );
            } catch (Exception e) {
                log.error("Rejected update of model {} with a caller-supplied connector: {}", modelId, e.getMessage());
                actionListener.onFailure(e);
                return;
            }
        }
        User user = RestActionUtils.getUserContext(client);
        boolean isSuperAdmin = isSuperAdminUserWrapper(clusterService, client);

        String[] excludes = new String[] { MLModel.MODEL_CONTENT_FIELD, MLModel.OLD_MODEL_CONTENT_FIELD };

        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<UpdateResponse> wrappedListener = ActionListener.runBefore(actionListener, context::restore);
            mlModelManager.getModel(modelId, tenantId, null, excludes, ActionListener.wrap(mlModel -> {
                if (mlModel == null) {
                    wrappedListener
                        .onFailure(
                            new OpenSearchStatusException(
                                "Failed to find model to update with the provided model id: " + modelId,
                                RestStatus.NOT_FOUND
                            )
                        );
                    return;
                }
                if (TenantAwareHelper.validateTenantResource(mlFeatureEnabledSetting, tenantId, mlModel.getTenantId(), actionListener)) {
                    if (!isModelDeploying(mlModel.getModelState())) {
                        FunctionName functionName = mlModel.getAlgorithm();
                        BaseModelConfig existingModelConfig = (BaseModelConfig) mlModel.getModelConfig();
                        if (modelConfig != null) {
                            try {
                                validateModelConfig(modelConfig, existingModelConfig, functionName);
                            } catch (Exception e) {
                                wrappedListener.onFailure(new OpenSearchStatusException(e.getMessage(), RestStatus.BAD_REQUEST));
                                return;
                            }
                        }
                        // TODO: Support update as well as model/user level throttling in all other DLModel categories
                        if (functionName == TEXT_EMBEDDING || functionName == REMOTE) {
                            if (mlModel.getIsHidden() != null && mlModel.getIsHidden()) {
                                if (isSuperAdmin) {
                                    updateRemoteOrTextEmbeddingModel(modelId, tenantId, updateModelInput, mlModel, user, wrappedListener);
                                } else {
                                    wrappedListener
                                        .onFailure(
                                            new OpenSearchStatusException(
                                                "User doesn't have privilege to perform this operation on this model",
                                                RestStatus.FORBIDDEN
                                            )
                                        );
                                }
                            } else {
                                modelAccessControlHelper
                                    .validateModelAccess(
                                        user,
                                        mlFeatureEnabledSetting,
                                        tenantId,
                                        modelId,
                                        mlModel.getModelGroupId(),
                                        MLUpdateModelAction.NAME,
                                        client,
                                        sdkClient,
                                        ActionListener.wrap(hasPermission -> {
                                            if (hasPermission) {
                                                updateRemoteOrTextEmbeddingModel(
                                                    modelId,
                                                    tenantId,
                                                    updateModelInput,
                                                    mlModel,
                                                    user,
                                                    wrappedListener
                                                );
                                            } else {
                                                wrappedListener
                                                    .onFailure(
                                                        new OpenSearchStatusException(
                                                            "User doesn't have privilege to perform this operation on this model, model ID "
                                                                + modelId,
                                                            RestStatus.FORBIDDEN
                                                        )
                                                    );
                                            }
                                        }, exception -> {
                                            log
                                                .error(
                                                    "Permission denied: Unable to update the model with ID {}. Details: {}",
                                                    modelId,
                                                    exception
                                                );
                                            wrappedListener.onFailure(exception);
                                        })
                                    );
                            }

                        } else {
                            wrappedListener
                                .onFailure(
                                    new OpenSearchStatusException(
                                        "The function category " + functionName.toString() + " is not supported at this time.",
                                        RestStatus.FORBIDDEN
                                    )
                                );
                        }
                    } else {
                        wrappedListener
                            .onFailure(
                                new OpenSearchStatusException(
                                    "Model is deploying. Please wait for the model to complete deployment. model ID " + modelId,
                                    RestStatus.CONFLICT
                                )
                            );
                    }
                }
            }, e -> wrappedListener.onFailure(e)));
        } catch (Exception e) {
            log.error("Failed to update ML model for {}", modelId, e);
            actionListener.onFailure(e);
        }
    }

    private void validateModelConfig(MLModelConfig modelConfig, BaseModelConfig existingModelConfig, FunctionName functionName) {
        BaseModelConfig baseModelConfig = (BaseModelConfig) modelConfig;
        String modelType = modelConfig.getModelType();

        // Only validate for text embedding models
        if (functionName != FunctionName.TEXT_EMBEDDING
            && !(functionName == FunctionName.REMOTE && "text_embedding".equalsIgnoreCase(modelType))) {
            return;
        }

        String suffix = functionName == FunctionName.REMOTE ? " must be provided for remote text embedding model" : " is null";

        // Validate embedding dimension
        if (baseModelConfig.getEmbeddingDimension() == null
            && (existingModelConfig == null || existingModelConfig.getEmbeddingDimension() == null)) {
            throw new IllegalArgumentException("Embedding dimension" + suffix);
        }

        // Validate framework type
        if (baseModelConfig.getFrameworkType() == null && (existingModelConfig == null || existingModelConfig.getFrameworkType() == null)) {
            throw new IllegalArgumentException("Framework type" + suffix);
        }

        // Validate space_type for remote models
        if (functionName == FunctionName.REMOTE) {
            Map<String, Object> currentConfig = baseModelConfig.getAdditionalConfig();
            Map<String, Object> existingConfig = existingModelConfig != null ? existingModelConfig.getAdditionalConfig() : null;

            if ((currentConfig == null || !currentConfig.containsKey("space_type"))
                && (existingConfig == null || !existingConfig.containsKey("space_type"))) {
                throw new IllegalArgumentException("Space type must be provided in additional_config for remote text embedding model");
            }
        }
    }

    private void updateRemoteOrTextEmbeddingModel(
        String modelId,
        String tenantId,
        MLUpdateModelInput updateModelInput,
        MLModel mlModel,
        User user,
        ActionListener<UpdateResponse> wrappedListener
    ) throws IOException {
        // Before any branch below writes a caller-supplied connector.
        if (updateModelInput.getUpdatedConnector() != null) {
            try {
                ConnectorProtocolValidator.validateSuppliedConnector(mlModel.getConnector(), updateModelInput.getUpdatedConnector());
            } catch (IllegalArgumentException e) {
                wrappedListener.onFailure(e);
                return;
            }
        }
        String newModelGroupId = (Strings.hasLength(updateModelInput.getModelGroupId())
            && !Objects.equals(updateModelInput.getModelGroupId(), mlModel.getModelGroupId())) ? updateModelInput.getModelGroupId() : null;
        String newConnectorId = Strings.hasLength(updateModelInput.getConnectorId()) ? updateModelInput.getConnectorId() : null;
        boolean isModelDeployed = isModelDeployed(mlModel.getModelState());
        // This flag is used to decide if we need to re-deploy the predictor(model) when updating the model cache.
        // If one of the internal connector, stand-alone connector id, model quota flag, model rate limiter, model interface,
        // and guardrails need update, we need to perform a re-deployment.
        boolean isPredictorUpdate = (updateModelInput.getConnector() != null)
            || (newConnectorId != null)
            || !Objects.equals(updateModelInput.getIsEnabled(), mlModel.getIsEnabled())
            || (updateModelInput.getGuardrails() != null)
            || (updateModelInput.getModelInterface() != null)
            || (updateModelInput.getBatchInferenceConfig() != null);
        if (MLRateLimiter.updateValidityPreCheck(mlModel.getRateLimiter(), updateModelInput.getRateLimiter())) {
            MLRateLimiter updatedRateLimiterConfig = MLRateLimiter.update(mlModel.getRateLimiter(), updateModelInput.getRateLimiter());
            updateModelInput.setRateLimiter(updatedRateLimiterConfig);
            // An un-constructable updatedRateLimiterConfig does not require predictor to be re-deployed.
            isPredictorUpdate = isPredictorUpdate || (updatedRateLimiterConfig.isValid());
        }
        // This flag is used to decide if we need to update the model cache
        boolean isUpdateModelCache = isPredictorUpdate && isModelDeployed;
        if (mlModel.getAlgorithm() == TEXT_EMBEDDING) {
            if (newConnectorId == null && updateModelInput.getConnector() == null) {
                updateModelWithRegisteringToAnotherModelGroup(
                    modelId,
                    newModelGroupId,
                    tenantId,
                    user,
                    updateModelInput,
                    wrappedListener,
                    isUpdateModelCache,
                    false
                );
            } else {
                wrappedListener
                    .onFailure(
                        new OpenSearchStatusException(
                            "Trying to update the connector or connector_id field on a local model.",
                            RestStatus.BAD_REQUEST
                        )
                    );
            }
        } else {
            // mlModel.getAlgorithm() == REMOTE
            if (newConnectorId == null) {
                if (updateModelInput.getConnector() != null) {
                    Connector connector = mlModel.getConnector();
                    if (connector == null) {
                        wrappedListener
                            .onFailure(
                                new OpenSearchStatusException(
                                    "Cannot update connector settings for this model. The model was created with a connector_id and does not have an inline connector.",
                                    RestStatus.BAD_REQUEST
                                )
                            );
                        return;
                    }
                    // The stored connector is already MCP, which means this model predates the checks that now
                    // refuse to attach one. Patching it cannot produce a usable model - the document carries MCP
                    // fields, so relabelling its protocol just moves the breakage - and supplying actions reads
                    // getActions() on it below, which is unimplemented and escapes as a 500. Same invariant as the
                    // connector API applies to a protocol crossing, stated from the other side.
                    if (ConnectorProtocols.isMcpProtocol(connector.getProtocol())) {
                        log.error("Rejected inline connector update for model {} backed by an MCP connector", modelId);
                        wrappedListener
                            .onFailure(
                                new OpenSearchStatusException(
                                    "Cannot update the inline connector of model "
                                        + modelId
                                        + ": it is an MCP connector [protocol "
                                        + connector.getProtocol()
                                        + "], which cannot back a model. Register the model against an inference connector instead.",
                                    RestStatus.BAD_REQUEST
                                )
                            );
                        return;
                    }
                    // A model's inline connector can have its protocol changed here, so apply the same
                    // supported-protocol and feature-flag checks the connector API applies, using the value
                    // the connector will have once the update is applied.
                    String updatedProtocol = updateModelInput.getConnector().getProtocol();
                    // See the matching comment in UpdateConnectorTransportAction: reported through the
                    // listener so the rejection is not logged as a permission denial.
                    try {
                        if (updatedProtocol != null) {
                            ConnectorProtocols.validateProtocol(updatedProtocol);
                            ConnectorProtocolValidator.validateProtocolEnabled(updatedProtocol, mlFeatureEnabledSetting);
                            // Connector.update() overwrites the protocol in place, so this would persist a model
                            // whose connector document says MCP while holding inference fields. Reading it back
                            // resolves the concrete class from that protocol, producing an MCP connector whose
                            // action accessors are unimplemented - the model becomes permanently unusable.
                            if (ConnectorProtocols.isMcpProtocol(updatedProtocol)) {
                                throw new OpenSearchStatusException(
                                    "Cannot change this model's connector to MCP protocol [" + updatedProtocol + "].",
                                    RestStatus.BAD_REQUEST
                                );
                            }
                        }
                        // Outside the protocol block: an update that only changes auth_config sets no protocol. Runs
                        // before update(), which changes the connector in place.
                        ConnectorProtocolValidator
                            .validateAuthAfterUpdate(
                                connector,
                                updatedProtocol,
                                updateModelInput.getConnector().getAuthConfig(),
                                updateModelInput.getConnector().getCredential(),
                                updateModelInput.getConnector().getParameters(),
                                mlFeatureEnabledSetting,
                                clusterService::state
                            );
                        ConnectorProtocolValidator
                            .validateMutualTlsSupportedAfterUpdate(
                                connector.getProtocol(),
                                connector.getConnectorClientConfig(),
                                updatedProtocol,
                                updateModelInput.getConnector().getConnectorClientConfig()
                            );
                        ConnectorProtocolValidator
                            .validateMutualTlsEnabledAfterUpdate(
                                connector.getConnectorClientConfig(),
                                updateModelInput.getConnector().getConnectorClientConfig(),
                                mlFeatureEnabledSetting
                            );
                        ConnectorProtocolValidator
                            .validateMutualTlsSchemeAfterUpdate(
                                connector.getActions(),
                                connector.getParameters(),
                                connector.getConnectorClientConfig(),
                                updateModelInput.getConnector().getActions(),
                                updateModelInput.getConnector().getParameters(),
                                updateModelInput.getConnector().getConnectorClientConfig()
                            );
                    } catch (Exception e) {
                        log.error("Rejected inline connector update for model {}", modelId, e);
                        wrappedListener.onFailure(e);
                        return;
                    }

                    // mlModel came from MLModelManager.parseAndReturnModel, which neither decrypts nor strips
                    // the credential, so connector.credential currently holds the stored ciphertext.
                    // Connector.update() keeps that value when the request supplies no credential of its own,
                    // and encrypt() only skips an empty map - so encrypting unconditionally would persist
                    // ciphertext-of-ciphertext and leave the credential unusable.
                    //
                    // So encrypt only what the request actually supplied. When it supplied nothing, the stored
                    // value is written back exactly as it was read. Note the field must be written back rather
                    // than omitted: whether an omitted field preserves the stored one depends on the metadata
                    // backend - the local index client issues a partial-document update that OpenSearch merges
                    // recursively, but the DynamoDB-backed client merges the stored source with a shallow
                    // top-level Map.putAll, which replaces the whole connector object. Omitting the credential
                    // there would drop it, and a REMOTE connector without one no longer parses, which makes the
                    // model document unreadable and undeletable.
                    Map<String, String> suppliedCredential = updateModelInput.getConnector().getCredential();
                    boolean hasSuppliedCredential = suppliedCredential != null && !suppliedCredential.isEmpty();
                    // Before update(), which changes the connector in place. The stored credential values are
                    // ciphertext; only their keys are needed.
                    boolean authOrProtocolTouched = ConnectorProtocolValidator
                        .touchesAuthOrProtocol(updateModelInput.getConnector().getAuthConfig(), updatedProtocol, connector.getProtocol())
                        || AuthConfigValidator.actionsAreJudgedAsNew(connector, updateModelInput.getConnector().getActions() != null);
                    Set<String> storedKeys = AuthConfigValidator.keysOf(connector.getCredential());
                    TokenEndpointAllowlist allowlist = mlFeatureEnabledSetting.getTrustedOAuth2TokenEndpoints();
                    ExtensionGrantAllowlist grants = mlFeatureEnabledSetting.getOAuth2ExtensionGrants();
                    boolean storedPassed = AuthConfigValidator.passes(connector, connector.getAuthConfig(), storedKeys, allowlist, grants);
                    connector.update(updateModelInput.getConnector());

                    // Only validate headers if connector actions were modified in this update
                    if (updateModelInput.getConnector() != null
                        && updateModelInput.getConnector().getActions() != null
                        && connector.getActions() != null) {
                        for (ConnectorAction action : connector.getActions()) {
                            Map<String, String> headers = action.getHeaders();
                            AbstractConnector.validateConnectorHeaders(headers, connector.getProtocol());
                        }
                    }
                    // A supplied credential replaces the stored one, so its keys are the ones the references must name.
                    Set<String> keyView = hasSuppliedCredential ? AuthConfigValidator.keysOf(suppliedCredential) : storedKeys;
                    try {
                        if (AuthConfigValidator
                            .validateOrGrandfather(
                                connector,
                                connector.getAuthConfig(),
                                keyView,
                                allowlist,
                                grants,
                                authOrProtocolTouched,
                                storedPassed
                            )) {
                            log
                                .warn(
                                    "Model {} keeps a stored inline auth_config that fails validation; this update leaves it unchanged",
                                    modelId
                                );
                        }
                        // A private key the supplied credential holds is parsed while it is plaintext.
                        AuthConfigValidator.validatePrivateKey(connector.getAuthConfig(), suppliedCredential);
                    } catch (IllegalArgumentException e) {
                        log.error("Rejected inline connector update for model {}", modelId, e);
                        wrappedListener.onFailure(e);
                        return;
                    }
                    ActionListener<Boolean> encryptSuccessfulListener = ActionListener.wrap(r -> {
                        connector.validateConnectorURL(trustedConnectorEndpointsRegex);
                        updateModelInput.setUpdatedConnector(connector);
                        updateModelInput.setConnector(null);

                        updateModelWithRegisteringToAnotherModelGroup(
                            modelId,
                            newModelGroupId,
                            tenantId,
                            user,
                            updateModelInput,
                            wrappedListener,
                            isUpdateModelCache,
                            hasSuppliedCredential
                        );
                    }, e -> {
                        log.error("Failed to encrypt connector settings for model {}", modelId, e);
                        wrappedListener.onFailure(e);
                    });
                    if (hasSuppliedCredential) {
                        connector.encrypt(mlEngine::encrypt, tenantId, encryptSuccessfulListener);
                    } else {
                        encryptSuccessfulListener.onResponse(true);
                    }
                } else {
                    updateModelWithRegisteringToAnotherModelGroup(
                        modelId,
                        newModelGroupId,
                        tenantId,
                        user,
                        updateModelInput,
                        wrappedListener,
                        isPredictorUpdate,
                        false
                    );
                }
            } else {
                updateModelWithNewStandAloneConnector(
                    modelId,
                    newModelGroupId,
                    newConnectorId,
                    tenantId,
                    mlModel,
                    user,
                    updateModelInput,
                    wrappedListener,
                    isUpdateModelCache
                );
            }
        }
    }

    private void updateModelWithNewStandAloneConnector(
        String modelId,
        String newModelGroupId,
        String newConnectorId,
        String tenantId,
        MLModel mlModel,
        User user,
        MLUpdateModelInput updateModelInput,
        ActionListener<UpdateResponse> wrappedListener,
        boolean isUpdateModelCache
    ) {
        if (Strings.hasLength(mlModel.getConnectorId())) {
            connectorAccessControlHelper
                .validateConnectorAccess(
                    sdkClient,
                    client,
                    newConnectorId,
                    tenantId,
                    mlFeatureEnabledSetting,
                    ActionListener.wrap(hasNewConnectorPermission -> {
                        if (hasNewConnectorPermission) {
                            // The new connector has to be one a model can predict with. Model register rejects MCP
                            // connectors for that reason; without the same check here a model could be registered
                            // against an http connector and then re-pointed at an MCP one, which only surfaces as
                            // an UnsupportedOperationException at deploy or predict time.
                            mlModelManager.getConnector(newConnectorId, tenantId, ActionListener.wrap(newConnector -> {
                                if (ConnectorProtocols.isMcpProtocol(newConnector.getProtocol())) {
                                    log.error("Rejected update of model {} onto MCP connector {}", modelId, newConnectorId);
                                    wrappedListener
                                        .onFailure(
                                            new OpenSearchStatusException(
                                                "Cannot update this model to use MCP connector: " + newConnectorId,
                                                RestStatus.BAD_REQUEST
                                            )
                                        );
                                    return;
                                }
                                updateModelWithRegisteringToAnotherModelGroup(
                                    modelId,
                                    newModelGroupId,
                                    tenantId,
                                    user,
                                    updateModelInput,
                                    wrappedListener,
                                    isUpdateModelCache,
                                    false
                                );
                            }, e -> {
                                log.error("Failed to load new connector {} while updating model {}", newConnectorId, modelId, e);
                                wrappedListener.onFailure(e);
                            }));
                        } else {
                            wrappedListener
                                .onFailure(
                                    new OpenSearchStatusException(
                                        "You don't have permission to update the connector, connector id: " + newConnectorId,
                                        RestStatus.FORBIDDEN
                                    )
                                );
                        }
                    }, exception -> {
                        log.error("Permission denied: Unable to update the connector with ID {}. Details: {}", newConnectorId, exception);
                        wrappedListener.onFailure(exception);
                    })
                );
        } else {
            wrappedListener
                .onFailure(
                    new OpenSearchStatusException(
                        "This remote does not have a connector_id field, maybe it uses an internal connector.",
                        RestStatus.BAD_REQUEST
                    )
                );
        }
    }

    private void updateModelWithRegisteringToAnotherModelGroup(
        String modelId,
        String newModelGroupId,
        String tenantId,
        User user,
        MLUpdateModelInput updateModelInput,
        ActionListener<UpdateResponse> wrappedListener,
        boolean isUpdateModelCache,
        boolean replaceConnectorCredential
    ) {
        // Bring the model index mapping up to date before writing to it. After an upgrade the mapping is
        // otherwise upgraded lazily (sync-up job, register), and an update that writes a field the old
        // mapping lacks (e.g. model_config.additional_config) would add it with a dynamic mapping that
        // conflicts with the new one, after which the mapping can no longer be upgraded.
        mlIndicesHandler.initModelIndexIfAbsent(ActionListener.wrap(indexReady -> {
            if (!indexReady) {
                wrappedListener.onFailure(new OpenSearchStatusException("Failed to init ML model index", RestStatus.INTERNAL_SERVER_ERROR));
                return;
            }
            writeModelUpdate(modelId, newModelGroupId, tenantId, user, updateModelInput, wrappedListener, isUpdateModelCache);
        }, e -> {
            log.error("Failed to init ML model index before updating model {}", modelId, e);
            wrappedListener.onFailure(e);
        }));
    }

    private void writeModelUpdate(
        String modelId,
        String newModelGroupId,
        String tenantId,
        User user,
        MLUpdateModelInput updateModelInput,
        ActionListener<UpdateResponse> wrappedListener,
        boolean isUpdateModelCache
    ) {
        UpdateRequest updateRequest = new UpdateRequest(ML_MODEL_INDEX, modelId);
        if (newModelGroupId != null) {
            modelAccessControlHelper
                .validateModelGroupAccess(
                    user,
                    newModelGroupId,
                    MLUpdateModelAction.NAME,
                    client,
                    ActionListener.wrap(hasNewModelGroupPermission -> {
                        if (hasNewModelGroupPermission) {
                            mlModelGroupManager
                                .getModelGroupResponse(sdkClient, newModelGroupId, ActionListener.wrap(newModelGroupResponse -> {
                                    buildUpdateRequest(
                                        modelId,
                                        newModelGroupId,
                                        updateRequest,
                                        updateModelInput,
                                        newModelGroupResponse,
                                        wrappedListener,
                                        isUpdateModelCache,
                                        replaceConnectorCredential
                                    );
                                },
                                    exception -> wrappedListener
                                        .onFailure(
                                            new OpenSearchStatusException(
                                                "Failed to find the model group with the provided model group id in the update model input, MODEL_GROUP_ID: "
                                                    + newModelGroupId,
                                                RestStatus.NOT_FOUND
                                            )
                                        )
                                ));
                        } else {
                            wrappedListener
                                .onFailure(
                                    new OpenSearchStatusException(
                                        "User Doesn't have privilege to re-link this model to the target model group due to no access to the target model group with model group ID "
                                            + newModelGroupId,
                                        RestStatus.FORBIDDEN
                                    )
                                );
                        }
                    }, exception -> {
                        log.error("Permission denied: Unable to update the model with ID {}. Details: {}", modelId, exception);
                        wrappedListener.onFailure(exception);
                    })
                );
        } else {
            buildUpdateRequest(
                modelId,
                tenantId,
                updateRequest,
                updateModelInput,
                wrappedListener,
                isUpdateModelCache,
                replaceConnectorCredential
            );
        }
    }

    private void buildUpdateRequest(
        String modelId,
        String tenantId,
        UpdateRequest updateRequest,
        MLUpdateModelInput updateModelInput,
        ActionListener<UpdateResponse> wrappedListener,
        boolean isUpdateModelCache,
        boolean replaceConnectorCredential
    ) {
        updateModelInput.setLastUpdateTime(Instant.now());
        UpdateDataObjectRequest updateDataObjectRequest = UpdateDataObjectRequest
            .builder()
            .index(updateRequest.index())
            .id(updateRequest.id())
            .tenantId(tenantId)
            .dataObject(updateModelInput)
            .build();
        // TODO: This should probably be default on update data object:
        // updateRequest.docAsUpsert(true);
        ActionListener<UpdateResponse> updateListener;
        if (isUpdateModelCache) {
            String[] targetNodeIds = getAllNodes();
            MLUpdateModelCacheNodesRequest mlUpdateModelCacheNodesRequest = new MLUpdateModelCacheNodesRequest(targetNodeIds, modelId);
            updateListener = getUpdateResponseListenerWithUpdateModelCache(modelId, wrappedListener, mlUpdateModelCacheNodesRequest);
        } else {
            updateListener = getUpdateResponseListener(modelId, wrappedListener);
        }
        initModelIndexThenWrite(wrappedListener, () -> {
            writeModel(updateDataObjectRequest, replaceConnectorCredential).whenComplete((ur, ut) -> {
                if (ut == null) {
                    try {
                        updateListener.onResponse(ur);
                    } catch (Exception e) {
                        updateListener.onFailure(e);
                    }
                } else {
                    Exception e = SdkClientUtils.unwrapAndConvertToException(ut);
                    updateListener.onFailure(e);
                }
            });
        });
    }

    private void buildUpdateRequest(
        String modelId,
        String newModelGroupId,
        UpdateRequest updateRequest,
        MLUpdateModelInput updateModelInput,
        GetResponse newModelGroupResponse,
        ActionListener<UpdateResponse> wrappedListener,
        boolean isUpdateModelCache,
        boolean replaceConnectorCredential
    ) {
        Map<String, Object> newModelGroupSourceMap = newModelGroupResponse.getSourceAsMap();
        String updatedVersion = incrementLatestVersion(newModelGroupSourceMap);
        updateModelInput.setVersion(updatedVersion);
        updateModelInput.setLastUpdateTime(Instant.now());
        UpdateDataObjectRequest updateModelGroupRequest = createUpdateModelGroupRequest(
            newModelGroupSourceMap,
            newModelGroupId,
            newModelGroupResponse.getSeqNo(),
            newModelGroupResponse.getPrimaryTerm(),
            Integer.parseInt(updatedVersion)
        );
        UpdateDataObjectRequest updateDataObjectRequest = UpdateDataObjectRequest
            .builder()
            .index(updateRequest.index())
            .id(updateRequest.id())
            .dataObject(updateModelInput)
            .build();
        // TODO: This should probably be default on update data object:
        // updateRequest.docAsUpsert(true);
        ActionListener<UpdateResponse> updateListener;
        if (isUpdateModelCache) {
            String[] targetNodeIds = getAllNodes();
            MLUpdateModelCacheNodesRequest mlUpdateModelCacheNodesRequest = new MLUpdateModelCacheNodesRequest(targetNodeIds, modelId);
            updateListener = getUpdateResponseListenerWithUpdateModelCache(modelId, wrappedListener, mlUpdateModelCacheNodesRequest);
        } else {
            updateListener = getUpdateResponseListener(modelId, wrappedListener);
        }
        // Before the model-group write as well, so a mapping failure leaves nothing half applied.
        initModelIndexThenWrite(wrappedListener, () -> {
            sdkClient.updateDataObjectAsync(updateModelGroupRequest).whenComplete((r, throwable) -> {
                if (throwable == null) {
                    writeModel(updateDataObjectRequest, replaceConnectorCredential).whenComplete((ur, ut) -> {
                        if (ut == null) {
                            try {
                                updateListener.onResponse(ur);
                            } catch (Exception e) {
                                updateListener.onFailure(e);
                            }
                        } else {
                            Exception e = SdkClientUtils.unwrapAndConvertToException(ut);
                            updateListener.onFailure(e);
                        }
                    });
                } else {
                    Exception e = SdkClientUtils.unwrapAndConvertToException(throwable);
                    log
                        .error(
                            "Failed to register ML model with model ID {} to the new model group with model group ID {}",
                            modelId,
                            newModelGroupId,
                            e
                        );
                    wrappedListener.onFailure(e);
                }
            });
        });
    }

    /**
     * As register does: brings the model index mapping up to date, so a document whose connector carries
     * {@code auth_config} is never mapped dynamically, then runs {@code write}. A failure fails {@code listener} instead.
     */
    private void initModelIndexThenWrite(ActionListener<UpdateResponse> listener, Runnable write) {
        mlIndicesHandler.initModelIndexIfAbsent(ActionListener.wrap(indexCreated -> {
            if (!indexCreated) {
                listener.onFailure(new RuntimeException("No response to create ML Model index"));
                return;
            }
            write.run();
        }, e -> {
            log.error("Failed to init ML model index", e);
            listener.onFailure(e);
        }));
    }

    private ActionListener<UpdateResponse> getUpdateResponseListenerWithUpdateModelCache(
        String modelId,
        ActionListener<UpdateResponse> wrappedListener,
        MLUpdateModelCacheNodesRequest mlUpdateModelCacheNodesRequest
    ) {
        return ActionListener.wrap(updateResponse -> {
            if (updateResponse != null && updateResponse.getResult() == DocWriteResponse.Result.UPDATED) {
                client.execute(MLUpdateModelCacheAction.INSTANCE, mlUpdateModelCacheNodesRequest, ActionListener.wrap(r -> {
                    if (r != null && isUpdateModelCacheSuccessOnAllNodes(r)) {
                        log.info("Successfully updated ML model cache with model ID {}", modelId);
                        wrappedListener.onResponse(updateResponse);
                    } else {
                        String[] nodeIds = getUpdateModelCacheFailedNodesList(r);
                        log
                            .error(
                                "Successfully update ML model index with model ID {} but update model cache was failed on following nodes {}, please retry or redeploy model manually.",
                                modelId,
                                Arrays.toString(nodeIds)
                            );
                        wrappedListener
                            .onFailure(
                                new RuntimeException(
                                    "Successfully update ML model index with model ID "
                                        + modelId
                                        + " but update model cache was failed on following nodes "
                                        + Arrays.toString(nodeIds)
                                        + ", please retry or redeploy model manually."
                                )
                            );
                    }
                }, e -> {
                    log.error("Failed to update ML model cache for model: " + modelId, e);
                    wrappedListener.onFailure(e);
                }));
            } else if (updateResponse != null && updateResponse.getResult() != DocWriteResponse.Result.UPDATED) {
                // The update response returned an unexpected status may indicate a failed update
                log
                    .warn(
                        "Update model for model {} got a result status other than update, result status: {}",
                        modelId,
                        updateResponse.getResult()
                    );
                wrappedListener.onResponse(updateResponse);
            } else {
                log.error("Failed to update ML model: " + modelId);
                wrappedListener.onFailure(new RuntimeException("Failed to update ML model: " + modelId));
            }
        }, exception -> {
            log.error("Failed to update ML model: " + modelId, exception);
            wrappedListener.onFailure(exception);
        });
    }

    private ActionListener<UpdateResponse> getUpdateResponseListener(String modelId, ActionListener<UpdateResponse> wrappedListener) {
        return ActionListener.wrap(updateResponse -> {
            if (updateResponse != null && updateResponse.getResult() == DocWriteResponse.Result.UPDATED) {
                log.info("Successfully update ML model with model ID {}", modelId);
                wrappedListener.onResponse(updateResponse);
            } else if (updateResponse != null && updateResponse.getResult() != DocWriteResponse.Result.UPDATED) {
                log
                    .warn(
                        "Update model for model {} got a result status other than update, result status: {}",
                        modelId,
                        updateResponse.getResult()
                    );
                wrappedListener.onResponse(updateResponse);
            } else {
                log.error("Failed to update ML model: " + modelId);
                wrappedListener.onFailure(new RuntimeException("Failed to update ML model: " + modelId));
            }
        }, exception -> {
            log.error("Failed to update ML model: " + modelId, exception);
            wrappedListener.onFailure(exception);
        });
    }

    private String incrementLatestVersion(Map<String, Object> modelGroupSourceMap) {
        return Integer.toString((int) modelGroupSourceMap.get(MLModelGroup.LATEST_VERSION_FIELD) + 1);
    }

    /**
     * Writes the model update. Normally this is a partial-document update. When the update replaces the credential
     * of the model's internal connector, a partial update can't be used: it merges object fields recursively, so
     * stored credential keys left out of the new credential (for example an AWS session_token) would stay. In that
     * case the stored model is read, the update is merged into it the same way a partial update would merge it, the
     * connector credential is replaced with the new one, and the whole document is written back. The write is gated
     * on the seq_no and primary_term of that read, so a write landing between the read and the put returns 409.
     */
    @SuppressWarnings("unchecked")
    private CompletionStage<UpdateResponse> writeModel(
        UpdateDataObjectRequest updateDataObjectRequest,
        boolean replaceConnectorCredential
    ) {
        if (!replaceConnectorCredential) {
            return sdkClient.updateDataObjectAsync(updateDataObjectRequest).thenApply(UpdateDataObjectResponse::updateResponse);
        }
        String modelId = updateDataObjectRequest.id();
        GetDataObjectRequest getDataObjectRequest = GetDataObjectRequest
            .builder()
            .index(updateDataObjectRequest.index())
            .id(modelId)
            .tenantId(updateDataObjectRequest.tenantId())
            .build();
        return sdkClient.getDataObjectAsync(getDataObjectRequest).thenCompose(getDataObjectResponse -> {
            GetResponse storedModel = getDataObjectResponse.getResponse();
            if (storedModel == null || !storedModel.isExists()) {
                throw new OpenSearchStatusException(
                    "Failed to find model to update with the provided model id: " + modelId,
                    RestStatus.NOT_FOUND
                );
            }
            // An owned copy, since the merge below changes it in place.
            Map<String, Object> source = new HashMap<>(storedModel.getSourceAsMap());
            Map<String, Object> changes;
            try {
                changes = XContentHelper
                    .convertToMap(
                        BytesReference
                            .bytes(updateDataObjectRequest.dataObject().toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS)),
                        false,
                        MediaTypeRegistry.JSON
                    )
                    .v2();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            // Taken before the merge: the merge combines the new credential with the stored one, and the new one has to
            // replace it on the merged connector, whatever the stored document held.
            Object updatedConnector = changes.get(MLUpdateModelInput.CONNECTOR_FIELD);
            boolean updatesCredential = updatedConnector instanceof Map
                && ((Map<String, Object>) updatedConnector).containsKey(CREDENTIAL_FIELD);
            Object requestedCredential = updatesCredential ? ((Map<String, Object>) updatedConnector).get(CREDENTIAL_FIELD) : null;
            Object newCredential = requestedCredential instanceof Map
                ? new HashMap<>((Map<String, Object>) requestedCredential)
                : requestedCredential;
            XContentHelper.update(source, changes, false);
            Object mergedConnector = source.get(MLUpdateModelInput.CONNECTOR_FIELD);
            if (updatesCredential) {
                if (mergedConnector instanceof Map) {
                    ((Map<String, Object>) mergedConnector).put(CREDENTIAL_FIELD, newCredential);
                } else {
                    log.warn("Model {} has no connector object after the merge, so its credential was not replaced", modelId);
                }
            }
            PutDataObjectRequest putDataObjectRequest = PutDataObjectRequest
                .builder()
                .index(updateDataObjectRequest.index())
                .id(modelId)
                .tenantId(updateDataObjectRequest.tenantId())
                .ifSeqNo(storedModel.getSeqNo())
                .ifPrimaryTerm(storedModel.getPrimaryTerm())
                .overwriteIfExists(true)
                .dataObject(source)
                .build();
            return sdkClient.putDataObjectAsync(putDataObjectRequest).handle((putDataObjectResponse, throwable) -> {
                if (throwable != null) {
                    Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                    if (ExceptionsHelper.status(cause) == RestStatus.CONFLICT) {
                        throw new CompletionException(
                            new OpenSearchStatusException(
                                "Model " + modelId + " was updated concurrently. Retry the update.",
                                RestStatus.CONFLICT,
                                cause
                            )
                        );
                    }
                    throw new CompletionException(cause);
                }
                IndexResponse indexResponse = putDataObjectResponse.indexResponse();
                if (indexResponse == null) {
                    throw new CompletionException(
                        new OpenSearchStatusException("Failed to update model " + modelId, RestStatus.INTERNAL_SERVER_ERROR)
                    );
                }
                return new UpdateResponse(
                    indexResponse.getShardInfo(),
                    indexResponse.getShardId(),
                    indexResponse.getId(),
                    indexResponse.getSeqNo(),
                    indexResponse.getPrimaryTerm(),
                    indexResponse.getVersion(),
                    // The model was read just before and the put is gated on that read, so this always overwrites an
                    // existing document. Report UPDATED: some metadata backends (DDB) report every put as CREATED, and
                    // the model cache refresh for a deployed model only runs on UPDATED.
                    DocWriteResponse.Result.UPDATED
                );
            });
        });
    }

    private UpdateDataObjectRequest createUpdateModelGroupRequest(
        Map<String, Object> modelGroupSourceMap,
        String modelGroupId,
        long seqNo,
        long primaryTerm,
        int updatedVersion
    ) {
        modelGroupSourceMap.put(MLModelGroup.LATEST_VERSION_FIELD, updatedVersion);
        modelGroupSourceMap.put(MLModelGroup.LAST_UPDATED_TIME_FIELD, Instant.now().toEpochMilli());
        ToXContentObject dataObject = new ToXContentObject() {
            @Override
            public XContentBuilder toXContent(XContentBuilder builder, Params params) throws IOException {
                builder.startObject();
                for (Entry<String, Object> e : modelGroupSourceMap.entrySet()) {
                    builder.field(e.getKey(), e.getValue());
                }
                return builder.endObject();
            }
        };
        return UpdateDataObjectRequest
            .builder()
            .index(ML_MODEL_GROUP_INDEX)
            .id(modelGroupId)
            .ifSeqNo(seqNo)
            .ifPrimaryTerm(primaryTerm)
            .dataObject(dataObject)
            .build();
    }

    private Boolean isModelDeployed(MLModelState mlModelState) {
        return mlModelState.equals(MLModelState.LOADED)
            || mlModelState.equals(MLModelState.PARTIALLY_LOADED)
            || mlModelState.equals(MLModelState.DEPLOYED)
            || mlModelState.equals(MLModelState.PARTIALLY_DEPLOYED);
    }

    private Boolean isModelDeploying(MLModelState mlModelState) {
        return mlModelState.equals(MLModelState.LOADING) || mlModelState.equals(MLModelState.DEPLOYING);
    }

    private String[] getAllNodes() {
        Iterator<DiscoveryNode> iterator = clusterService.state().nodes().iterator();
        List<String> nodeIds = new ArrayList<>();
        while (iterator.hasNext()) {
            nodeIds.add(iterator.next().getId());
        }
        return nodeIds.toArray(new String[0]);
    }

    private boolean isUpdateModelCacheSuccessOnAllNodes(MLUpdateModelCacheNodesResponse updateModelCacheNodesResponse) {
        return updateModelCacheNodesResponse.failures() == null || updateModelCacheNodesResponse.failures().isEmpty();
    }

    private String[] getUpdateModelCacheFailedNodesList(MLUpdateModelCacheNodesResponse updateModelCacheNodesResponse) {
        if (updateModelCacheNodesResponse == null) {
            return getAllNodes();
        } else {
            List<String> nodeIds = new ArrayList<>();
            for (FailedNodeException failedNodeException : updateModelCacheNodesResponse.failures()) {
                nodeIds.add(failedNodeException.nodeId());
            }
            return nodeIds.toArray(new String[0]);
        }
    }

    @VisibleForTesting
    boolean isSuperAdminUserWrapper(ClusterService clusterService, Client client) {
        return RestActionUtils.isSuperAdminUser(clusterService, client);
    }
}
