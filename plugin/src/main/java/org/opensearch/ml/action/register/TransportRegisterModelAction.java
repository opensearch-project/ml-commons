/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.register;

import static org.opensearch.ml.common.MLTask.STATE_FIELD;
import static org.opensearch.ml.common.MLTaskState.FAILED;
import static org.opensearch.ml.common.connector.ConnectorAction.ActionType.PREDICT;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_ALLOW_MODEL_URL;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_URL_REGEX;
import static org.opensearch.ml.common.utils.ModelInterfaceUtils.updateRegisterModelInputModelInterfaceFieldsByConnector;
import static org.opensearch.ml.engine.algorithms.metrics_correlation.MetricsCorrelation.MCORR_MODEL_URL;
import static org.opensearch.ml.task.MLTaskManager.TASK_SEMAPHORE_TIMEOUT;
import static org.opensearch.ml.utils.MLExceptionUtils.LOCAL_MODEL_DISABLED_ERR_MSG;
import static org.opensearch.ml.utils.MLExceptionUtils.LOCAL_MODEL_MULTI_TENANCY_ERR_MSG;
import static org.opensearch.ml.utils.MLExceptionUtils.logException;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.util.Strings;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionListenerResponseHandler;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.cluster.DiscoveryNodeHelper;
import org.opensearch.ml.common.FunctionName;
import org.opensearch.ml.common.MLTask;
import org.opensearch.ml.common.MLTaskState;
import org.opensearch.ml.common.MLTaskType;
import org.opensearch.ml.common.connector.AbstractConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.auth.AuthConfigValidator;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorAction;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorRequest;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorResponse;
import org.opensearch.ml.common.transport.forward.MLForwardAction;
import org.opensearch.ml.common.transport.forward.MLForwardInput;
import org.opensearch.ml.common.transport.forward.MLForwardRequest;
import org.opensearch.ml.common.transport.forward.MLForwardRequestType;
import org.opensearch.ml.common.transport.forward.MLForwardResponse;
import org.opensearch.ml.common.transport.model_group.MLRegisterModelGroupInput;
import org.opensearch.ml.common.transport.register.MLRegisterModelAction;
import org.opensearch.ml.common.transport.register.MLRegisterModelInput;
import org.opensearch.ml.common.transport.register.MLRegisterModelRequest;
import org.opensearch.ml.common.transport.register.MLRegisterModelResponse;
import org.opensearch.ml.common.utils.MLResourceIdUtils;
import org.opensearch.ml.engine.ModelHelper;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.ml.model.MLModelGroupManager;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.stats.MLStats;
import org.opensearch.ml.task.MLTaskDispatcher;
import org.opensearch.ml.task.MLTaskManager;
import org.opensearch.ml.utils.ConnectorProtocolValidator;
import org.opensearch.ml.utils.MLExceptionUtils;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.tasks.Task;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class TransportRegisterModelAction extends HandledTransportAction<ActionRequest, MLRegisterModelResponse> {
    TransportService transportService;
    ModelHelper modelHelper;
    MLIndicesHandler mlIndicesHandler;
    MLModelManager mlModelManager;
    MLTaskManager mlTaskManager;
    ClusterService clusterService;
    ThreadPool threadPool;
    Client client;
    private final SdkClient sdkClient;

    Settings settings;
    DiscoveryNodeHelper nodeFilter;
    MLTaskDispatcher mlTaskDispatcher;
    MLStats mlStats;
    volatile String trustedUrlRegex;

    private List<String> trustedConnectorEndpointsRegex;

    ModelAccessControlHelper modelAccessControlHelper;
    private volatile boolean isModelUrlAllowed;

    ConnectorAccessControlHelper connectorAccessControlHelper;
    MLModelGroupManager mlModelGroupManager;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Inject
    public TransportRegisterModelAction(
        TransportService transportService,
        ActionFilters actionFilters,
        ModelHelper modelHelper,
        MLIndicesHandler mlIndicesHandler,
        MLModelManager mlModelManager,
        MLTaskManager mlTaskManager,
        ClusterService clusterService,
        Settings settings,
        ThreadPool threadPool,
        Client client,
        SdkClient sdkClient,
        DiscoveryNodeHelper nodeFilter,
        MLTaskDispatcher mlTaskDispatcher,
        MLStats mlStats,
        ModelAccessControlHelper modelAccessControlHelper,
        ConnectorAccessControlHelper connectorAccessControlHelper,
        MLModelGroupManager mlModelGroupManager,
        MLFeatureEnabledSetting mlFeatureEnabledSetting
    ) {
        super(MLRegisterModelAction.NAME, transportService, actionFilters, MLRegisterModelRequest::new);
        this.transportService = transportService;
        this.modelHelper = modelHelper;
        this.mlIndicesHandler = mlIndicesHandler;
        this.mlModelManager = mlModelManager;
        this.mlTaskManager = mlTaskManager;
        this.clusterService = clusterService;
        this.threadPool = threadPool;
        this.client = client;
        this.sdkClient = sdkClient;
        this.nodeFilter = nodeFilter;
        this.mlTaskDispatcher = mlTaskDispatcher;
        this.mlStats = mlStats;
        this.modelAccessControlHelper = modelAccessControlHelper;
        this.connectorAccessControlHelper = connectorAccessControlHelper;
        this.mlModelGroupManager = mlModelGroupManager;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
        this.settings = settings;

        trustedUrlRegex = ML_COMMONS_TRUSTED_URL_REGEX.get(settings);
        clusterService.getClusterSettings().addSettingsUpdateConsumer(ML_COMMONS_TRUSTED_URL_REGEX, it -> trustedUrlRegex = it);

        isModelUrlAllowed = ML_COMMONS_ALLOW_MODEL_URL.get(settings);
        clusterService.getClusterSettings().addSettingsUpdateConsumer(ML_COMMONS_ALLOW_MODEL_URL, it -> isModelUrlAllowed = it);

        trustedConnectorEndpointsRegex = ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.get(settings);
        clusterService
            .getClusterSettings()
            .addSettingsUpdateConsumer(ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX, it -> trustedConnectorEndpointsRegex = it);
    }

    /**
     * Whether the registration stores a local model, routed the same way as MLModelManager.uploadModel: a url, or
     * neither a remote function name nor a connector id. This covers more than the DL function names.
     */
    private static boolean registersLocalModel(MLRegisterModelInput registerModelInput) {
        return registerModelInput.getUrl() != null
            || (registerModelInput.getFunctionName() != FunctionName.REMOTE && registerModelInput.getConnectorId() == null);
    }

    @Override
    protected void doExecute(Task task, ActionRequest request, ActionListener<MLRegisterModelResponse> listener) {
        MLRegisterModelRequest registerModelRequest = MLRegisterModelRequest.fromActionRequest(request);
        MLRegisterModelInput registerModelInput = registerModelRequest.getRegisterModelInput();
        if (!TenantAwareHelper.validateTenantId(mlFeatureEnabledSetting, registerModelInput.getTenantId(), listener)) {
            return;
        }
        MLResourceIdUtils.validateCustomModelId(registerModelInput.getModelId());
        if (mlFeatureEnabledSetting.isMultiTenancyEnabled() && registersLocalModel(registerModelInput)) {
            listener.onFailure(new OpenSearchStatusException(LOCAL_MODEL_MULTI_TENANCY_ERR_MSG, RestStatus.BAD_REQUEST));
            return;
        }
        if (FunctionName.isDLModel(registerModelInput.getFunctionName()) && !mlFeatureEnabledSetting.isLocalModelEnabled()) {
            throw new OpenSearchStatusException(LOCAL_MODEL_DISABLED_ERR_MSG, RestStatus.BAD_REQUEST);
        }
        if (registerModelInput.getUrl() != null && !isModelUrlAllowed && !isMetricsCorrelation(registerModelInput)) {
            throw new IllegalArgumentException(
                "To upload custom model user needs to enable allow_registering_model_via_url settings. Otherwise please use OpenSearch pre-trained models."
            );
        }
        boolean isSuperAdmin = isSuperAdminUserWrapper(clusterService, client);
        registerModelInput.setIsHidden(isSuperAdmin);
        if (StringUtils.isEmpty(registerModelInput.getModelGroupId())) {
            mlModelGroupManager
                .validateUniqueModelGroupName(
                    registerModelInput.getModelName(),
                    registerModelInput.getTenantId(),
                    ActionListener.wrap(modelGroups -> {
                        if (modelGroups != null
                            && modelGroups.getHits().getTotalHits() != null
                            && modelGroups.getHits().getTotalHits().value() != 0) {
                            String modelGroupIdOfTheNameProvided = modelGroups.getHits().getAt(0).getId();
                            registerModelInput.setModelGroupId(modelGroupIdOfTheNameProvided);
                            checkUserAccess(registerModelInput, listener, true);
                        } else {
                            doRegister(registerModelInput, listener);
                        }
                    }, e -> {
                        log.error("Failed to search model group index", e);
                        listener.onFailure(e);
                    })
                );
        } else {
            checkUserAccess(registerModelInput, listener, false);
        }
    }

    private boolean isMetricsCorrelation(MLRegisterModelInput registerModelInput) {
        return registerModelInput.getFunctionName() == FunctionName.METRICS_CORRELATION
            && registerModelInput.getUrl().equals(MCORR_MODEL_URL);
    }

    private void checkUserAccess(
        MLRegisterModelInput registerModelInput,
        ActionListener<MLRegisterModelResponse> listener,
        Boolean isModelNameAlreadyExisting
    ) {
        User user = RestActionUtils.getUserContext(client);
        modelAccessControlHelper
            .validateModelGroupAccess(
                user,
                mlFeatureEnabledSetting,
                registerModelInput.getTenantId(),
                registerModelInput.getModelGroupId(),
                MLRegisterModelAction.NAME,
                client,
                sdkClient,
                ActionListener.wrap(access -> {
                    if (access) {
                        doRegister(registerModelInput, listener);
                        return;
                    }
                    // if the user does not have access, we need to check three more conditions before throwing exception.
                    // if we are checking the access based on the name provided in the input, we let user know the name is already used by a
                    // model group they do not have access to.
                    if (isModelNameAlreadyExisting) {
                        // This case handles when user is using the same pre-trained model already registered by another user on the
                        // cluster.
                        // The only way here is for the user to first create model group and use its ID in the request
                        if (registerModelInput.getUrl() == null
                            && registerModelInput.getFunctionName() != FunctionName.REMOTE
                            && registerModelInput.getConnectorId() == null) {
                            listener
                                .onFailure(
                                    new IllegalArgumentException(
                                        "Without a model group ID, the system will use the model name {"
                                            + registerModelInput.getModelName()
                                            + "} to create a new model group. However, this name is taken by another group with id {"
                                            + registerModelInput.getModelGroupId()
                                            + "} you can't access. To register this pre-trained model, create a new model group and use its ID in your request."
                                    )
                                );
                        } else {
                            listener
                                .onFailure(
                                    new IllegalArgumentException(
                                        "The name {"
                                            + registerModelInput.getModelName()
                                            + "} you provided is unavailable because it is used by another model group with id {"
                                            + registerModelInput.getModelGroupId()
                                            + "} to which you do not have access. Please provide a different name."
                                    )
                                );
                        }
                        return;
                    }
                    // if user does not have access to the model group ID provided in the input, we let user know they do not have access to
                    // the
                    // specified model group
                    listener
                        .onFailure(
                            new OpenSearchStatusException(
                                "You don't have permissions to perform this operation on this model.",
                                RestStatus.FORBIDDEN
                            )
                        );
                }, listener::onFailure)
            );
    }

    private void doRegister(MLRegisterModelInput registerModelInput, ActionListener<MLRegisterModelResponse> listener) {
        FunctionName functionName = registerModelInput.getFunctionName();
        if (FunctionName.REMOTE == functionName) {
            if (Strings.isNotBlank(registerModelInput.getConnectorId())) {
                // An inline connector is persisted alongside connector_id (MLModelManager.performIndexRemoteModel
                // writes both), and it is the one deploy reads first, so it cannot be left unchecked just because a
                // connector_id was also supplied - validateInternalConnector below never runs on this branch. This
                // is request content, so no access check is owed before rejecting it.
                Connector inlineConnector = registerModelInput.getConnector();
                if (inlineConnector != null) {
                    // Same order as validateInternalConnector uses on the other branch, so the same request content
                    // does not report a different status depending on whether a connector_id happens to accompany it.
                    // Reported through the listener: a throw here would reach the failure handler of whichever
                    // listener called this method, and be logged under that handler's message.
                    try {
                        ConnectorProtocolValidator.validateProtocolEnabled(inlineConnector.getProtocol(), mlFeatureEnabledSetting);
                        ConnectorProtocolValidator
                            .validateAuth(
                                inlineConnector.getProtocol(),
                                inlineConnector.getAuthConfig(),
                                inlineConnector.getParameters(),
                                mlFeatureEnabledSetting,
                                clusterService::state
                            );
                        AuthConfigValidator
                            .validate(
                                inlineConnector,
                                inlineConnector.getAuthConfig(),
                                AuthConfigValidator.keysOf(inlineConnector.getCredential()),
                                mlFeatureEnabledSetting.getTrustedOAuth2TokenEndpoints(),
                                mlFeatureEnabledSetting.getOAuth2ExtensionGrants()
                            );
                        // The inline credential is still plaintext here, so a referenced private key is parsed now.
                        AuthConfigValidator.validatePrivateKey(inlineConnector.getAuthConfig(), inlineConnector.getCredential());
                    } catch (Exception e) {
                        log.error("Rejected model registration: the inline connector failed the protocol or auth_config check", e);
                        listener.onFailure(e);
                        return;
                    }
                }
                if (inlineConnector != null && ConnectorProtocols.isMcpProtocol(inlineConnector.getProtocol())) {
                    log.error("Rejected model registration with an inline MCP connector, protocol {}", inlineConnector.getProtocol());
                    listener
                        .onFailure(
                            new IllegalArgumentException(
                                "Cannot create a model from an inline MCP connector: protocol ["
                                    + inlineConnector.getProtocol()
                                    + "] does not define a predict action."
                            )
                        );
                    return;
                }
                connectorAccessControlHelper
                    .validateConnectorAccess(
                        sdkClient,
                        client,
                        registerModelInput.getConnectorId(),
                        registerModelInput.getTenantId(),
                        mlFeatureEnabledSetting,
                        ActionListener.wrap(r -> {
                            if (Boolean.TRUE.equals(r)) {
                                // The connector is fetched even when the request carries its own interface, because
                                // it is also what tells us whether the model can be backed by this connector at all.
                                mlModelManager
                                    .getConnector(
                                        registerModelInput.getConnectorId(),
                                        registerModelInput.getTenantId(),
                                        ActionListener.wrap(connector -> {
                                            // Checked by protocol rather than by type: mcp_streamable_http is a
                                            // sibling of McpConnector, not a subclass, and an instanceof check
                                            // lets it through to a preset model interface lookup that reads its
                                            // actions and throws UnsupportedOperationException.
                                            if (ConnectorProtocols.isMcpProtocol(connector.getProtocol())) {
                                                // Wording kept exactly as it was before this check moved off
                                                // instanceof, so callers matching on the message still work.
                                                log
                                                    .error(
                                                        "Rejected model registration against MCP connector {}",
                                                        registerModelInput.getConnectorId()
                                                    );
                                                listener
                                                    .onFailure(
                                                        new IllegalArgumentException(
                                                            "Cannot Create a Model from MCP Connector: "
                                                                + registerModelInput.getConnectorId()
                                                        )
                                                    );
                                                return;
                                            }
                                            // An interface supplied on the request wins over the connector's preset.
                                            if (registerModelInput.getModelInterface() == null) {
                                                updateRegisterModelInputModelInterfaceFieldsByConnector(registerModelInput, connector);
                                            }
                                            createModelGroup(registerModelInput, listener);
                                        }, e -> {
                                            log
                                                .error(
                                                    "Failed to load connector {} while registering a model",
                                                    registerModelInput.getConnectorId(),
                                                    e
                                                );
                                            listener.onFailure(e);
                                        })
                                    );
                            } else {
                                listener
                                    .onFailure(
                                        new OpenSearchStatusException(
                                            "You don't have permission to use the connector provided, connector id: "
                                                + registerModelInput.getConnectorId(),
                                            RestStatus.FORBIDDEN
                                        )
                                    );
                            }
                        }, e -> {
                            log
                                .error(
                                    "You don't have permission to use the connector provided, connector id: {}",
                                    registerModelInput.getConnectorId(),
                                    e
                                );
                            listener.onFailure(e);
                        })
                    );
            } else {
                validateInternalConnector(registerModelInput);
                ActionListener<MLCreateConnectorResponse> dryRunResultListener = ActionListener.wrap(res -> {
                    log.info("Dry run create connector successfully");
                    if (registerModelInput.getModelInterface() == null) {
                        updateRegisterModelInputModelInterfaceFieldsByConnector(registerModelInput);
                    }
                    createModelGroup(registerModelInput, listener);
                }, e -> {
                    log.error(e.getMessage(), e);
                    listener.onFailure(e);
                });
                MLCreateConnectorRequest mlCreateConnectorRequest = createDryRunConnectorRequest(registerModelInput.getTenantId());
                client.execute(MLCreateConnectorAction.INSTANCE, mlCreateConnectorRequest, dryRunResultListener);
            }
        } else if (registerModelInput.getConnector() != null || Strings.isNotBlank(registerModelInput.getConnectorId())) {
            // uploadModel() routes any registration carrying a connector_id down the remote-model writer whatever
            // the function name, so these fields are persisted rather than ignored - unvalidated, and without the
            // connector-access check the REMOTE branch performs. A connector only means anything to a remote model,
            // so refuse the combination instead of storing a document no API can repair. Model update already
            // refuses connector edits for non-remote models, so the two paths now agree.
            log
                .error(
                    "Rejected registration of a {} model carrying a connector, which only applies to remote models",
                    registerModelInput.getFunctionName()
                );
            listener
                .onFailure(
                    new IllegalArgumentException(
                        "A connector or connector_id can only be used with function_name ["
                            + FunctionName.REMOTE
                            + "], but this request uses ["
                            + registerModelInput.getFunctionName()
                            + "]."
                    )
                );
        } else {
            createModelGroup(registerModelInput, listener);
        }
    }

    private void createModelGroup(MLRegisterModelInput registerModelInput, ActionListener<MLRegisterModelResponse> listener) {
        if (Strings.isEmpty(registerModelInput.getModelGroupId())) {
            MLRegisterModelGroupInput mlRegisterModelGroupInput = createRegisterModelGroupRequest(registerModelInput);
            mlModelGroupManager.createModelGroup(mlRegisterModelGroupInput, ActionListener.wrap(modelGroupId -> {
                registerModelInput.setModelGroupId(modelGroupId);
                registerModelInput.setDoesVersionCreateModelGroup(true);
                registerModel(registerModelInput, listener);
            }, e -> {
                logException("Failed to create Model Group", e, log);
                listener.onFailure(e);
            }));
        } else {
            registerModelInput.setDoesVersionCreateModelGroup(false);
            registerModel(registerModelInput, listener);
        }
    }

    private MLCreateConnectorRequest createDryRunConnectorRequest(final String tenantId) {
        MLCreateConnectorInput createConnectorInput = MLCreateConnectorInput.builder().dryRun(true).build();
        createConnectorInput.setTenantId(tenantId);
        return new MLCreateConnectorRequest(createConnectorInput);
    }

    private void validateInternalConnector(MLRegisterModelInput registerModelInput) {
        if (registerModelInput.getConnector() == null) {
            log.error("You must provide connector content when creating a remote model without providing connector id!");
            throw new IllegalArgumentException("You must provide connector content when creating a remote model without connector id!");
        }
        Connector connector = registerModelInput.getConnector();
        // An inline connector establishes a protocol just as the connector API does, so it has to honour the
        // same opt-in feature flags. Otherwise a gated protocol is reachable by attaching it to a model.
        // Checked ahead of the validations below so a protocol left disabled reports as disabled rather
        // than as whatever the next validation happens to find.
        ConnectorProtocolValidator.validateProtocolEnabled(connector.getProtocol(), mlFeatureEnabledSetting);
        ConnectorProtocolValidator
            .validateAuth(
                connector.getProtocol(),
                connector.getAuthConfig(),
                connector.getParameters(),
                mlFeatureEnabledSetting,
                clusterService::state
            );
        // An MCP connector carries no actions, so every action accessor used below - and later by the preset
        // model interface lookup - throws UnsupportedOperationException on one. Reject it before reading any
        // of them, otherwise an unusable request escapes as a 500 "Not implemented." instead of a 4xx.
        if (ConnectorProtocols.isMcpProtocol(connector.getProtocol())) {
            log.error("Rejected model registration with an inline MCP connector, protocol {}", connector.getProtocol());
            throw new IllegalArgumentException(
                "Cannot create a model from an inline MCP connector: protocol ["
                    + connector.getProtocol()
                    + "] does not define a predict action."
            );
        }
        if (connector.getActionEndpoint(PREDICT.name(), connector.getParameters()) == null) {
            log.error("Connector endpoint is required when creating a remote model without connector id!");
            throw new IllegalArgumentException("Connector endpoint is required when creating a remote model without connector id!");
        }
        ConnectorProtocolValidator.validateMutualTlsSupported(connector.getProtocol(), connector.getConnectorClientConfig());
        ConnectorProtocolValidator.validateMutualTlsEnabled(connector.getConnectorClientConfig(), mlFeatureEnabledSetting);
        ConnectorProtocolValidator
            .validateMutualTlsScheme(connector.getActions(), connector.getParameters(), connector.getConnectorClientConfig());
        // check if the connector url is trusted
        // if the model is a hidden model, that means Superuser of this domain or cloud provider is settings up this
        // model, so no need to verify the connector endpoint as trusted or not
        if (!registerModelInput.getIsHidden()) {
            connector.validateConnectorURL(trustedConnectorEndpointsRegex);
        }

        for (ConnectorAction action : connector.getActions()) {
            Map<String, String> headers = action.getHeaders();
            AbstractConnector.validateConnectorHeaders(headers, connector.getProtocol());
        }
        // A hidden model skips only the endpoint allowlist above; its auth_config is validated like any other.
        AuthConfigValidator
            .validate(
                connector,
                connector.getAuthConfig(),
                AuthConfigValidator.keysOf(connector.getCredential()),
                mlFeatureEnabledSetting.getTrustedOAuth2TokenEndpoints(),
                mlFeatureEnabledSetting.getOAuth2ExtensionGrants()
            );
        // The inline credential is still plaintext here, so a referenced private key is parsed now.
        AuthConfigValidator.validatePrivateKey(connector.getAuthConfig(), connector.getCredential());
    }

    private void registerModel(MLRegisterModelInput registerModelInput, ActionListener<MLRegisterModelResponse> listener) {
        Pattern pattern = Pattern.compile(trustedUrlRegex);
        String url = registerModelInput.getUrl();
        if (url != null) {
            boolean validUrl = pattern.matcher(url).find();
            if (!validUrl) {
                throw new IllegalArgumentException("URL can't match trusted url regex");
            }
        }

        boolean isAsync = registerModelInput.getFunctionName() != FunctionName.REMOTE;
        MLTask mlTask = MLTask
            .builder()
            .async(isAsync)
            .taskType(MLTaskType.REGISTER_MODEL)
            .functionName(registerModelInput.getFunctionName())
            .createTime(Instant.now())
            .lastUpdateTime(Instant.now())
            .state(MLTaskState.CREATED)
            .workerNodes(ImmutableList.of(clusterService.localNode().getId()))
            .tenantId(registerModelInput.getTenantId())
            .build();

        if (!isAsync) {
            mlTaskManager.createMLTask(mlTask, ActionListener.wrap(response -> {
                String taskId = response.getId();
                mlTask.setTaskId(taskId);
                mlModelManager.registerMLRemoteModel(sdkClient, registerModelInput, mlTask, listener);
            }, e -> {
                logException("Failed to register model", e, log);
                listener.onFailure(e);
            }));
            return;
        }
        mlTaskDispatcher.dispatch(registerModelInput.getFunctionName(), ActionListener.wrap(node -> {
            String nodeId = node.getId();
            mlTask.setWorkerNodes(ImmutableList.of(nodeId));

            mlTaskManager.createMLTask(mlTask, ActionListener.wrap(response -> {
                String taskId = response.getId();
                mlTask.setTaskId(taskId);
                listener.onResponse(new MLRegisterModelResponse(taskId, MLTaskState.CREATED.name()));

                ActionListener<MLForwardResponse> forwardActionListener = ActionListener.wrap(res -> {
                    log.debug("Register model response: {}", res);
                    if (!clusterService.localNode().getId().equals(nodeId)) {
                        mlTaskManager.remove(taskId);
                    }
                }, ex -> {
                    logException("Failed to register model", ex, log);
                    mlTaskManager
                        .updateMLTask(
                            taskId,
                            registerModelInput.getTenantId(),
                            ImmutableMap.of(MLTask.ERROR_FIELD, MLExceptionUtils.getRootCauseMessage(ex), STATE_FIELD, FAILED),
                            TASK_SEMAPHORE_TIMEOUT,
                            true
                        );
                });
                try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
                    mlTaskManager.add(mlTask, Arrays.asList(nodeId));
                    MLForwardInput forwardInput = MLForwardInput
                        .builder()
                        .requestType(MLForwardRequestType.REGISTER_MODEL)
                        .registerModelInput(registerModelInput)
                        .mlTask(mlTask)
                        .build();
                    MLForwardRequest forwardRequest = new MLForwardRequest(forwardInput);
                    transportService
                        .sendRequest(
                            node,
                            MLForwardAction.NAME,
                            forwardRequest,
                            new ActionListenerResponseHandler<>(forwardActionListener, MLForwardResponse::new)
                        );
                } catch (Exception e) {
                    forwardActionListener.onFailure(e);
                }
            }, e -> {
                logException("Failed to register model", e, log);
                listener.onFailure(e);
            }));
        }, e -> {
            logException("Failed to register model", e, log);
            listener.onFailure(e);
        }));
    }

    private MLRegisterModelGroupInput createRegisterModelGroupRequest(MLRegisterModelInput registerModelInput) {
        return MLRegisterModelGroupInput
            .builder()
            .name(registerModelInput.getModelName())
            .description(registerModelInput.getDescription())
            .backendRoles(registerModelInput.getBackendRoles())
            .modelAccessMode(registerModelInput.getAccessMode())
            .isAddAllBackendRoles(registerModelInput.getAddAllBackendRoles())
            .tenantId(registerModelInput.getTenantId())
            .build();
    }

    // this method is only to stub static method.
    @VisibleForTesting
    boolean isSuperAdminUserWrapper(ClusterService clusterService, Client client) {
        return RestActionUtils.isSuperAdminUser(clusterService, client);
    }
}
