/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.connector;

import static org.opensearch.ml.common.CommonValue.ML_CONNECTOR_INDEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.opensearch.action.ActionRequest;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.util.CollectionUtils;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.connector.AbstractConnector;
import org.opensearch.ml.common.connector.CertificateProcessor;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.auth.AuthConfigValidator;
import org.opensearch.ml.common.exception.MLValidationException;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorAction;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorRequest;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorResponse;
import org.opensearch.ml.common.utils.MLResourceIdUtils;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.engine.exceptions.MetaDataException;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.utils.ConnectorProtocolValidator;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.PutDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class TransportCreateConnectorAction extends HandledTransportAction<ActionRequest, MLCreateConnectorResponse> {
    private static final CertificateProcessor CERTIFICATE_PROCESSOR = new CertificateProcessor();
    private final MLIndicesHandler mlIndicesHandler;
    private final Client client;
    private final ClusterService clusterService;
    private final SdkClient sdkClient;
    private final MLEngine mlEngine;
    private final MLModelManager mlModelManager;

    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;
    private final ConnectorAccessControlHelper connectorAccessControlHelper;

    private volatile List<String> trustedConnectorEndpointsRegex;

    @Inject
    public TransportCreateConnectorAction(
        TransportService transportService,
        ActionFilters actionFilters,
        MLIndicesHandler mlIndicesHandler,
        Client client,
        SdkClient sdkClient,
        MLEngine mlEngine,
        ConnectorAccessControlHelper connectorAccessControlHelper,
        Settings settings,
        ClusterService clusterService,
        MLModelManager mlModelManager,
        MLFeatureEnabledSetting mlFeatureEnabledSetting
    ) {
        super(MLCreateConnectorAction.NAME, transportService, actionFilters, MLCreateConnectorRequest::new);
        this.mlIndicesHandler = mlIndicesHandler;
        this.client = client;
        this.clusterService = clusterService;
        this.sdkClient = sdkClient;
        this.mlEngine = mlEngine;
        this.connectorAccessControlHelper = connectorAccessControlHelper;
        this.mlModelManager = mlModelManager;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
        trustedConnectorEndpointsRegex = ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.get(settings);
        clusterService
            .getClusterSettings()
            .addSettingsUpdateConsumer(ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX, it -> trustedConnectorEndpointsRegex = it);
    }

    @Override
    protected void doExecute(Task task, ActionRequest request, ActionListener<MLCreateConnectorResponse> responseListener) {
        MLCreateConnectorRequest mlCreateConnectorRequest = MLCreateConnectorRequest.fromActionRequest(request);
        MLCreateConnectorInput mlCreateConnectorInput = mlCreateConnectorRequest.getMlCreateConnectorInput();
        User user = RestActionUtils.getUserContext(client);
        // A dry run writes nothing, so it gets no attribution line.
        ActionListener<MLCreateConnectorResponse> listener = mlCreateConnectorInput.isDryRun()
            ? responseListener
            : RestActionUtils
                .logOnSuccess(
                    log,
                    response -> "Connector "
                        + response.getConnectorId()
                        + " created ("
                        + RestActionUtils.actorForLog(user)
                        + ", "
                        + RestActionUtils.fieldNamesForLog(mlCreateConnectorInput)
                        + ")",
                    responseListener
                );
        if (mlCreateConnectorInput.getActions() != null) {
            for (ConnectorAction action : mlCreateConnectorInput.getActions()) {
                Map<String, String> headers = action.getHeaders();
                AbstractConnector.validateConnectorHeaders(headers, mlCreateConnectorInput.getProtocol());
            }
        }
        try {
            ConnectorProtocolValidator.validateProtocolEnabled(mlCreateConnectorInput.getProtocol(), mlFeatureEnabledSetting);
            // Before the dry-run return below, so a dry run gets these checks too. AuthConfigValidator runs only on the
            // real request, after that return.
            ConnectorProtocolValidator
                .validateAuth(
                    mlCreateConnectorInput.getProtocol(),
                    mlCreateConnectorInput.getAuthConfig(),
                    mlCreateConnectorInput.getParameters(),
                    mlFeatureEnabledSetting,
                    clusterService::state
                );
            ConnectorProtocolValidator
                .validateMutualTlsSupported(mlCreateConnectorInput.getProtocol(), mlCreateConnectorInput.getConnectorClientConfig());
            ConnectorProtocolValidator.validateMutualTlsEnabled(mlCreateConnectorInput.getConnectorClientConfig(), mlFeatureEnabledSetting);
            ConnectorProtocolValidator
                .validateMutualTlsScheme(
                    mlCreateConnectorInput.getActions(),
                    mlCreateConnectorInput.getParameters(),
                    mlCreateConnectorInput.getConnectorClientConfig()
                );
            ConnectorProtocolValidator
                .validateMcpMutualTlsScheme(
                    mlCreateConnectorInput.getProtocol(),
                    mlCreateConnectorInput.getUrl(),
                    mlCreateConnectorInput.getConnectorClientConfig()
                );
        } catch (Exception e) {
            listener.onFailure(e);
            return;
        }
        if (!TenantAwareHelper.validateTenantId(mlFeatureEnabledSetting, mlCreateConnectorInput.getTenantId(), listener)) {
            return;
        }
        MLResourceIdUtils.validateCustomDocumentId(mlCreateConnectorInput.getConnectorId(), "connector id");
        if (mlCreateConnectorInput.isDryRun()) {
            MLCreateConnectorResponse response = new MLCreateConnectorResponse(MLCreateConnectorInput.DRY_RUN_CONNECTOR_NAME);
            listener.onResponse(response);
            return;
        }
        String connectorName = mlCreateConnectorInput.getName();
        try {
            XContentBuilder builder = XContentFactory.jsonBuilder();
            mlCreateConnectorInput.toXContent(builder, ToXContent.EMPTY_PARAMS);
            Connector connector = Connector.createConnector(builder, mlCreateConnectorInput.getProtocol());
            connector.validateConnectorURL(trustedConnectorEndpointsRegex);
            // Fail fast: otherwise an invalid mutual TLS configuration is only caught at execution
            // time, and then on every single request the connector serves.
            validateMutualTlsConfig(connector);
            AuthConfigValidator
                .validate(
                    connector,
                    connector.getAuthConfig(),
                    AuthConfigValidator.keysOf(connector.getCredential()),
                    mlFeatureEnabledSetting.getTrustedOAuth2TokenEndpoints(),
                    mlFeatureEnabledSetting.getOAuth2ExtensionGrants()
                );
            // The credential is still plaintext here; it is encrypted just before the write. A private key the
            // configuration references is parsed while it is, so a key that could not sign is refused now.
            AuthConfigValidator.validatePrivateKey(connector.getAuthConfig(), connector.getCredential());

            String connectorId = mlCreateConnectorInput.getConnectorId();
            if (connectorAccessControlHelper.accessControlNotEnabled(user)) {
                validateSecurityDisabledOrConnectorAccessControlDisabled(mlCreateConnectorInput);
                indexConnector(connector, connectorId, listener);
            } else {
                validateRequest4AccessControl(mlCreateConnectorInput, user);
                if (Boolean.TRUE.equals(mlCreateConnectorInput.getAddAllBackendRoles())) {
                    mlCreateConnectorInput.setBackendRoles(user.getBackendRoles());
                }
                connector.setBackendRoles(mlCreateConnectorInput.getBackendRoles());
                connector.setOwner(user);
                connector.setAccess(mlCreateConnectorInput.getAccess());
                indexConnector(connector, connectorId, listener);
            }
        } catch (MetaDataException e) {
            log.error("The masterKey for credential encryption is missing in connector creation");
            listener.onFailure(e);
        } catch (Exception e) {
            log.error("Failed to create connector {}", connectorName, e);
            listener.onFailure(e);
        }
    }

    private void indexConnector(Connector connector, String connectorId, ActionListener<MLCreateConnectorResponse> listener) {
        ActionListener<Boolean> encryptSuccessfulListener = ActionListener.wrap(res -> {
            log.info("connector created, indexing into the connector system index");
            mlIndicesHandler.initMLConnectorIndex(ActionListener.wrap(indexCreated -> {
                if (!indexCreated) {
                    listener.onFailure(new RuntimeException("No response to create ML Connector index"));
                    return;
                }
                try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
                    Instant currentTime = Instant.now();
                    connector.setCreatedTime(currentTime);
                    connector.setLastUpdateTime(currentTime);
                    PutDataObjectRequest.Builder putRequestBuilder = PutDataObjectRequest
                        .builder()
                        .tenantId(connector.getTenantId())
                        .index(ML_CONNECTOR_INDEX)
                        .dataObject(connector);
                    if (connectorId != null) {
                        putRequestBuilder.id(connectorId).overwriteIfExists(false);
                    }
                    sdkClient.putDataObjectAsync(putRequestBuilder.build()).whenComplete((r, throwable) -> {
                        context.restore();
                        if (throwable != null) {
                            Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                            log.error("Failed to create ML connector", cause);
                            listener.onFailure(MLResourceIdUtils.toDocumentAlreadyExistsException(connectorId, "connector id", cause));
                        } else {
                            try {
                                IndexResponse indexResponse = r.indexResponse();
                                log
                                    .info(
                                        "Connector creation result: {}, connector id: {}",
                                        indexResponse.getResult(),
                                        indexResponse.getId()
                                    );
                                listener.onResponse(new MLCreateConnectorResponse(indexResponse.getId()));
                            } catch (Exception e) {
                                listener.onFailure(e);
                            }
                        }
                    });
                } catch (Exception e) {
                    log.error("Failed to save ML connector", e);
                    listener.onFailure(e);
                }
            }, e -> {
                log.error("Failed to init ML connector index", e);
                listener.onFailure(e);
            }));
        }, e -> {
            log.error("Failed to encrypt credentials in connector", e);
            listener.onFailure(e);
        });
        connector.encrypt(mlEngine::encrypt, connector.getTenantId(), encryptSuccessfulListener);
    }

    /**
     * Rejects an invalid mutual TLS configuration. MLValidationException carries no REST status, so
     * it surfaces as 500; translating it keeps a malformed request a 400, consistent with the other
     * validation in this action.
     */
    private static void validateMutualTlsConfig(Connector connector) {
        try {
            CERTIFICATE_PROCESSOR.validateCertificateConfig(connector.getConnectorClientConfig(), connector.getCredential());
        } catch (MLValidationException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    static void validateRequest4AccessControl(MLCreateConnectorInput input, User user) {
        Boolean isAddAllBackendRoles = input.getAddAllBackendRoles();
        if (ConnectorAccessControlHelper.isAdmin(user)) {
            if (Boolean.TRUE.equals(isAddAllBackendRoles)) {
                throw new IllegalArgumentException("Admin can't add all backend roles");
            }
        }
        AccessMode accessMode = input.getAccess();
        if (accessMode == null) {
            if (!CollectionUtils.isEmpty(input.getBackendRoles()) || Boolean.TRUE.equals(isAddAllBackendRoles)) {
                input.setAccess(AccessMode.RESTRICTED);
                accessMode = AccessMode.RESTRICTED;
            } else {
                input.setAccess(AccessMode.PRIVATE);
                accessMode = AccessMode.PRIVATE;
            }
        }
        if (AccessMode.PUBLIC == accessMode || AccessMode.PRIVATE == accessMode) {
            if (!CollectionUtils.isEmpty(input.getBackendRoles()) || Boolean.TRUE.equals(isAddAllBackendRoles)) {
                throw new IllegalArgumentException("You can specify backend roles only for a connector with the restricted access mode.");
            }
        }
        if (AccessMode.RESTRICTED == accessMode) {
            if (Boolean.TRUE.equals(isAddAllBackendRoles)) {
                if (!CollectionUtils.isEmpty(input.getBackendRoles())) {
                    throw new IllegalArgumentException("You can't specify backend roles and add all backend roles to true at same time.");
                }
                if (CollectionUtils.isEmpty(user.getBackendRoles())) {
                    throw new IllegalArgumentException("You must have at least one backend role to create a connector.");
                }
            } else {
                // check backend_roles parameter
                if (CollectionUtils.isEmpty(input.getBackendRoles())) {
                    throw new IllegalArgumentException(
                        "You must specify at least one backend role or make the connector public/private for registering it."
                    );
                } else if (!ConnectorAccessControlHelper.isAdmin(user)
                    && !new HashSet<>(user.getBackendRoles()).containsAll(input.getBackendRoles())) {
                    throw new IllegalArgumentException("You don't have the backend roles specified.");
                }
            }
        }
    }

    static void validateSecurityDisabledOrConnectorAccessControlDisabled(MLCreateConnectorInput input) {
        if (input.getAccess() != null || input.getAddAllBackendRoles() != null || !CollectionUtils.isEmpty(input.getBackendRoles())) {
            throw new IllegalArgumentException(
                "You cannot specify connector access control parameters because the Security plugin or connector access control is disabled on your cluster."
            );
        }
    }

}
