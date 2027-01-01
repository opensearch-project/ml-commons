/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.connector;

import static org.opensearch.ml.common.CommonValue.ML_CONNECTOR_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.Strings;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.connector.AbstractConnector;
import org.opensearch.ml.common.connector.CertificateProcessor;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorAction;
import org.opensearch.ml.common.connector.ConnectorClientConfig;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.McpConnector;
import org.opensearch.ml.common.connector.McpStreamableHttpConnector;
import org.opensearch.ml.common.connector.auth.AuthConfigValidator;
import org.opensearch.ml.common.connector.auth.ExtensionGrantAllowlist;
import org.opensearch.ml.common.connector.auth.TokenEndpointAllowlist;
import org.opensearch.ml.common.exception.MLValidationException;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;
import org.opensearch.ml.common.transport.connector.MLUpdateConnectorAction;
import org.opensearch.ml.common.transport.connector.MLUpdateConnectorRequest;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.engine.indices.MLIndicesHandler;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.utils.ConnectorProtocolValidator;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.PutDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.SearchDataObjectRequest;
import org.opensearch.remote.metadata.client.UpdateDataObjectRequest;
import org.opensearch.remote.metadata.client.UpdateDataObjectResponse;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.search.SearchHit;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.fetch.subphase.FetchSourceContext;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import lombok.extern.log4j.Log4j2;

@Log4j2
@FieldDefaults(level = AccessLevel.PRIVATE)
public class UpdateConnectorTransportAction extends HandledTransportAction<ActionRequest, UpdateResponse> {
    private static final CertificateProcessor CERTIFICATE_PROCESSOR = new CertificateProcessor();
    final Client client;
    final SdkClient sdkClient;

    final ConnectorAccessControlHelper connectorAccessControlHelper;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;
    final MLModelManager mlModelManager;
    final MLEngine mlEngine;
    final MLIndicesHandler mlIndicesHandler;
    final ClusterService clusterService;
    volatile List<String> trustedConnectorEndpointsRegex;

    @Inject
    public UpdateConnectorTransportAction(
        TransportService transportService,
        ActionFilters actionFilters,
        Client client,
        SdkClient sdkClient,
        ConnectorAccessControlHelper connectorAccessControlHelper,
        MLModelManager mlModelManager,
        Settings settings,
        ClusterService clusterService,
        MLEngine mlEngine,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        MLIndicesHandler mlIndicesHandler
    ) {
        super(MLUpdateConnectorAction.NAME, transportService, actionFilters, MLUpdateConnectorRequest::new);
        this.client = client;
        this.sdkClient = sdkClient;
        this.connectorAccessControlHelper = connectorAccessControlHelper;
        this.mlModelManager = mlModelManager;
        this.mlEngine = mlEngine;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
        this.mlIndicesHandler = mlIndicesHandler;
        this.clusterService = clusterService;
        trustedConnectorEndpointsRegex = ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX.get(settings);
        clusterService
            .getClusterSettings()
            .addSettingsUpdateConsumer(ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX, it -> trustedConnectorEndpointsRegex = it);
    }

    @Override
    protected void doExecute(Task task, ActionRequest request, ActionListener<UpdateResponse> listener) {
        MLUpdateConnectorRequest mlUpdateConnectorAction = MLUpdateConnectorRequest.fromActionRequest(request);
        MLCreateConnectorInput mlCreateConnectorInput = mlUpdateConnectorAction.getUpdateContent();
        if (!TenantAwareHelper.validateTenantId(mlFeatureEnabledSetting, mlCreateConnectorInput.getTenantId(), listener)) {
            return;
        }
        String connectorId = mlUpdateConnectorAction.getConnectorId();
        String tenantId = mlCreateConnectorInput.getTenantId();
        FetchSourceContext fetchSourceContext = new FetchSourceContext(true, Strings.EMPTY_ARRAY, Strings.EMPTY_ARRAY);
        GetDataObjectRequest getDataObjectRequest = GetDataObjectRequest
            .builder()
            .index(ML_CONNECTOR_INDEX)
            .id(connectorId)
            .tenantId(tenantId)
            .fetchSourceContext(fetchSourceContext)
            .build();
        User user = RestActionUtils.getUserContext(client);
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            connectorAccessControlHelper
                .getConnector(sdkClient, client, context, getDataObjectRequest, connectorId, ActionListener.wrap(connector -> {
                    // context is already restored here
                    // Fetched with its stored credential so the auth_config checks below can see its key names. Only
                    // the names are kept: the object written back holds no ciphertext.
                    Set<String> storedKeys = AuthConfigValidator.keysOf(connector.getCredential());
                    connector.removeCredential();
                    if (TenantAwareHelper.validateTenantResource(mlFeatureEnabledSetting, tenantId, connector.getTenantId(), listener)) {
                        boolean hasPermission = connectorAccessControlHelper.validateConnectorAccess(client, connector);
                        if (hasPermission) {
                            // An update may change the protocol, so the protocol is validated against the
                            // supported list and against its opt-in feature flag here, using the value the
                            // connector will actually have once the update is applied. The update parse path
                            // skips MLCreateConnectorInput's validation block, so neither check has run yet.
                            String updatedProtocol = mlUpdateConnectorAction.getUpdateContent().getProtocol();
                            // Reported through the listener directly rather than by throwing. A throw here would
                            // be routed to the enclosing listener's failure consumer, which logs it as a
                            // permission denial, so an operator debugging a rejected protocol would be told the
                            // wrong thing.
                            try {
                                validateAccessControlUpdate(mlCreateConnectorInput, connector, user);
                                if (updatedProtocol != null) {
                                    ConnectorProtocols.validateProtocol(updatedProtocol);
                                    ConnectorProtocolValidator.validateProtocolEnabled(updatedProtocol, mlFeatureEnabledSetting);
                                    // Crossing the MCP boundary changes which class the stored document parses back
                                    // into - an MCP connector carries no actions, an inference one does - while the
                                    // document keeps the fields of the old family. The connector, and any model
                                    // referencing it, is then read back as a shape whose accessors are missing or
                                    // unimplemented. The "models are still using this connector" check below does not
                                    // cover this: it only looks at deployed models, so a connector referenced solely
                                    // by a registered-but-undeployed model passes it.
                                    if (ConnectorProtocols.isMcpProtocol(updatedProtocol) != ConnectorProtocols
                                        .isMcpProtocol(connector.getProtocol())) {
                                        throw new OpenSearchStatusException(
                                            "Cannot change connector protocol from ["
                                                + connector.getProtocol()
                                                + "] to ["
                                                + updatedProtocol
                                                + "]: an MCP connector and an inference connector are not interchangeable.",
                                            RestStatus.BAD_REQUEST
                                        );
                                    }
                                }
                                // Outside the protocol block: an update that only changes auth_config sets no protocol.
                                // Runs before update(), which changes the connector in place.
                                ConnectorProtocolValidator
                                    .validateAuthAfterUpdate(
                                        connector,
                                        updatedProtocol,
                                        mlCreateConnectorInput.getAuthConfig(),
                                        mlCreateConnectorInput.getCredential(),
                                        mlCreateConnectorInput.getParameters(),
                                        mlFeatureEnabledSetting,
                                        clusterService::state
                                    );
                                ConnectorProtocolValidator
                                    .validateMutualTlsSupportedAfterUpdate(
                                        connector.getProtocol(),
                                        connector.getConnectorClientConfig(),
                                        updatedProtocol,
                                        mlUpdateConnectorAction.getUpdateContent().getConnectorClientConfig()
                                    );
                                ConnectorProtocolValidator
                                    .validateMutualTlsEnabledAfterUpdate(
                                        connector.getConnectorClientConfig(),
                                        mlUpdateConnectorAction.getUpdateContent().getConnectorClientConfig(),
                                        mlFeatureEnabledSetting
                                    );
                                // An MCP connector carries no actions - reading them throws and would escape as a
                                // 500 - so its endpoint scheme is checked on the top-level url instead. The
                                // protocol-crossing check above means the stored protocol settles which applies.
                                if (ConnectorProtocols.isMcpProtocol(connector.getProtocol())) {
                                    ConnectorProtocolValidator
                                        .validateMcpMutualTlsSchemeAfterUpdate(
                                            connector.getProtocol(),
                                            mcpUrl(connector),
                                            connector.getConnectorClientConfig(),
                                            mlUpdateConnectorAction.getUpdateContent().getUrl(),
                                            mlUpdateConnectorAction.getUpdateContent().getConnectorClientConfig()
                                        );
                                } else {
                                    ConnectorProtocolValidator
                                        .validateMutualTlsSchemeAfterUpdate(
                                            connector.getActions(),
                                            connector.getParameters(),
                                            connector.getConnectorClientConfig(),
                                            mlUpdateConnectorAction.getUpdateContent().getActions(),
                                            mlUpdateConnectorAction.getUpdateContent().getParameters(),
                                            mlUpdateConnectorAction.getUpdateContent().getConnectorClientConfig()
                                        );
                                }
                            } catch (Exception e) {
                                log.error("Rejected connector update for connector id {}", connectorId, e);
                                listener.onFailure(e);
                                return;
                            }

                            boolean storedMutualTls = connector.getConnectorClientConfig() != null
                                && Boolean.TRUE.equals(connector.getConnectorClientConfig().getMutualTlsEnabled());
                            // Before update(), which changes the connector in place.
                            boolean authOrProtocolTouched = ConnectorProtocolValidator
                                .touchesAuthOrProtocol(mlCreateConnectorInput.getAuthConfig(), updatedProtocol, connector.getProtocol())
                                || AuthConfigValidator.actionsAreJudgedAsNew(connector, mlCreateConnectorInput.getActions() != null);
                            TokenEndpointAllowlist allowlist = mlFeatureEnabledSetting.getTrustedOAuth2TokenEndpoints();
                            ExtensionGrantAllowlist grants = mlFeatureEnabledSetting.getOAuth2ExtensionGrants();
                            boolean storedPassed = AuthConfigValidator
                                .passes(connector, connector.getAuthConfig(), storedKeys, allowlist, grants);
                            connector.update(mlUpdateConnectorAction.getUpdateContent());

                            // Only validate headers if actions were modified in this update
                            MLCreateConnectorInput updateContent = mlUpdateConnectorAction.getUpdateContent();
                            // An MCP connector has no actions, so reading them below throws. update() also silently
                            // drops any actions supplied for one, so the request is meaningless either way - say so
                            // rather than failing as an unclassified error.
                            if (updateContent.getActions() != null && ConnectorProtocols.isMcpProtocol(connector.getProtocol())) {
                                log.error("Rejected actions on MCP connector update for connector id {}", connectorId);
                                listener
                                    .onFailure(
                                        new OpenSearchStatusException(
                                            "Connector actions are not supported for protocol [" + connector.getProtocol() + "].",
                                            RestStatus.BAD_REQUEST
                                        )
                                    );
                                return;
                            }
                            if (updateContent.getActions() != null && connector.getActions() != null) {
                                for (ConnectorAction action : connector.getActions()) {
                                    Map<String, String> headers = action.getHeaders();
                                    AbstractConnector.validateConnectorHeaders(headers, connector.getProtocol());
                                }
                            }
                            // Before encrypt(): reject an invalid mutual TLS configuration up front rather
                            // than on every request the updated connector serves.
                            validateMutualTlsConfig(connector, updateContent, storedMutualTls);
                            // Not inside the encrypt listener below, which would report a rejection as an encryption
                            // failure. A credential in the request replaces the stored one, so its keys are the ones
                            // the references must name.
                            Map<String, String> requestCredential = updateContent.getCredential();
                            Set<String> keyView = requestCredential != null && !requestCredential.isEmpty()
                                ? AuthConfigValidator.keysOf(requestCredential)
                                : storedKeys;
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
                                            "Connector {} keeps a stored auth_config that fails validation; this update leaves it unchanged",
                                            connectorId
                                        );
                                }
                                // A private key the request credential holds is parsed while it is plaintext.
                                AuthConfigValidator.validatePrivateKey(connector.getAuthConfig(), requestCredential);
                            } catch (IllegalArgumentException e) {
                                log.error("Rejected connector update for connector id {}", connectorId, e);
                                listener.onFailure(e);
                                return;
                            }

                            ActionListener<Boolean> encryptCredentialListener = ActionListener.wrap(r -> {
                                connector.validateConnectorURL(trustedConnectorEndpointsRegex);
                                connector.setLastUpdateTime(Instant.now());
                                // As create does: the index mapping is brought up to date before the write, so a
                                // document that carries auth_config is never mapped dynamically.
                                mlIndicesHandler.initMLConnectorIndex(ActionListener.wrap(indexCreated -> {
                                    if (!indexCreated) {
                                        listener.onFailure(new RuntimeException("No response to create ML Connector index"));
                                        return;
                                    }
                                    // The credential was removed from the connector after its key names were taken, so a partial
                                    // update keeps the stored credential when this update doesn't set one. A partial update also
                                    // merges the credential map, though, so when this update does set one the whole document is
                                    // written instead: otherwise a key left out of the new credential (for example an old
                                    // session_token) would stay and keep being used.
                                    boolean replaceCredential = updateContent.getCredential() != null
                                        && !updateContent.getCredential().isEmpty();
                                    try (ThreadContext.StoredContext innerContext = client.threadPool().getThreadContext().stashContext()) {
                                        updateUndeployedConnector(
                                            connectorId,
                                            tenantId,
                                            writeListener -> writeConnector(
                                                connectorId,
                                                tenantId,
                                                connector,
                                                replaceCredential,
                                                writeListener
                                            ),
                                            ActionListener.runBefore(listener, innerContext::restore)
                                        );
                                    }
                                }, e -> {
                                    log.error("Failed to init ML connector index", e);
                                    listener.onFailure(e);
                                }));
                            }, e -> {
                                log.error("Failed to encrypt credentials in connector", e);
                                listener.onFailure(e);
                            });
                            connector.encrypt(mlEngine::encrypt, tenantId, encryptCredentialListener);
                        } else {
                            listener
                                .onFailure(
                                    new OpenSearchStatusException(
                                        "You don't have permission to update the connector, connector id: " + connectorId,
                                        RestStatus.FORBIDDEN
                                    )
                                );
                        }
                    }
                }, exception -> {
                    log.error("Permission denied: Unable to update the connector with ID {}. Details: {}", connectorId, exception);
                    listener.onFailure(exception);
                }), true);
        } catch (Exception e) {
            log.error("Failed to update ML connector for connector id {}. Details {}:", connectorId, e);
            listener.onFailure(e);
        }
    }

    private void validateAccessControlUpdate(MLCreateConnectorInput input, Connector connector, User user) {
        if (input.getAccess() == null && input.getBackendRoles() == null && input.getAddAllBackendRoles() == null) {
            return;
        }
        if (connectorAccessControlHelper.accessControlNotEnabled(user)) {
            TransportCreateConnectorAction.validateSecurityDisabledOrConnectorAccessControlDisabled(input);
            // Create's check leaves at most an empty list, which on update would wipe the stored roles.
            input.setBackendRoles(null);
            return;
        }
        if (!ConnectorAccessControlHelper.isOwner(connector.getOwner(), user) && !ConnectorAccessControlHelper.isAdmin(user)) {
            throw new OpenSearchStatusException("Only owner or admin can update access control data.", RestStatus.FORBIDDEN);
        }
        AccessMode requestedAccess = input.getAccess();
        // An owner-less connector without a mode is served as public.
        if (requestedAccess == null) {
            input.setAccess(connector.getAccess() == null ? AccessMode.PUBLIC : connector.getAccess());
        }
        TransportCreateConnectorAction.validateRequest4AccessControl(input, user);
        if (Boolean.TRUE.equals(input.getAddAllBackendRoles())) {
            input.setBackendRoles(user.getBackendRoles());
        } else if (input.getAccess() != AccessMode.RESTRICTED) {
            // update() ignores a null list, so clearing the stored roles needs an empty one.
            input.setBackendRoles(new ArrayList<>());
        }
        // Persist only a mode the caller sent; an inferred mode on a legacy owner-less connector would match Search's public clause.
        input.setAccess(requestedAccess);
    }

    /** The server url of an MCP connector; the two MCP classes share no type that declares it. */
    private static String mcpUrl(Connector connector) {
        if (connector instanceof McpConnector) {
            return ((McpConnector) connector).getUrl();
        }
        if (connector instanceof McpStreamableHttpConnector) {
            return ((McpStreamableHttpConnector) connector).getUrl();
        }
        return null;
    }

    /**
     * Rejects an invalid mutual TLS configuration. MLValidationException carries no REST status, so
     * it surfaces as 500; translating it keeps a malformed request a 400, consistent with the other
     * validation in this action.
     *
     * <p>The connector being updated arrives with its credentials stripped by
     * {@code ConnectorAccessControlHelper#getConnector}, so certificate presence can only be judged
     * when this update supplies credentials of its own. Otherwise the certificates may well be
     * stored and simply invisible here, and only the credential-independent settings are checked -
     * validating presence unconditionally would reject every update to a working mutual TLS
     * connector. A connector that did not have mutual TLS before has no stored certificates to rely
     * on, so turning it on requires the certificates in the same update.
     */
    private static void validateMutualTlsConfig(Connector connector, MLCreateConnectorInput updateContent, boolean storedMutualTls) {
        try {
            Map<String, String> credential = updateContent.getCredential();
            ConnectorClientConfig config = connector.getConnectorClientConfig();
            if (credential != null && !credential.isEmpty()) {
                CERTIFICATE_PROCESSOR.validateCertificateConfig(config, credential);
            } else if (!storedMutualTls && config != null && Boolean.TRUE.equals(config.getMutualTlsEnabled())) {
                throw new IllegalArgumentException(
                    "Enabling mutual_tls_enabled requires the client certificate credentials in the same update"
                );
            } else {
                CERTIFICATE_PROCESSOR.validateMutualTlsSettings(connector.getConnectorClientConfig());
            }
        } catch (MLValidationException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /**
     * Writes the updated connector: the whole document when {@code replaceDocument} is set, otherwise a partial update
     * that keeps stored fields the connector object doesn't carry (its credential, removed after its key names were taken).
     */
    private void writeConnector(
        String connectorId,
        String tenantId,
        Connector connector,
        boolean replaceDocument,
        ActionListener<UpdateResponse> listener
    ) {
        if (!replaceDocument) {
            UpdateDataObjectRequest updateDataObjectRequest = UpdateDataObjectRequest
                .builder()
                .index(ML_CONNECTOR_INDEX)
                .id(connectorId)
                .tenantId(tenantId)
                .dataObject(connector)
                .build();
            sdkClient.updateDataObjectAsync(updateDataObjectRequest).whenComplete((r, throwable) -> {
                handleUpdateDataObjectCompletionStage(r, throwable, listener);
            });
            return;
        }
        // Read the connector again for its seq_no and primary_term and gate the put on them, so the put neither
        // re-creates a connector deleted since it was loaded nor overwrites a write that landed after this read.
        GetDataObjectRequest getDataObjectRequest = GetDataObjectRequest
            .builder()
            .index(ML_CONNECTOR_INDEX)
            .id(connectorId)
            .tenantId(tenantId)
            .build();
        sdkClient.getDataObjectAsync(getDataObjectRequest).whenComplete((getDataObjectResponse, getThrowable) -> {
            if (getThrowable != null) {
                listener.onFailure(SdkClientUtils.unwrapAndConvertToException(getThrowable));
                return;
            }
            GetResponse storedConnector = getDataObjectResponse == null ? null : getDataObjectResponse.getResponse();
            if (storedConnector == null || !storedConnector.isExists()) {
                listener
                    .onFailure(
                        new OpenSearchStatusException(
                            "Failed to find connector to update with the provided connector id: " + connectorId,
                            RestStatus.NOT_FOUND
                        )
                    );
                return;
            }
            PutDataObjectRequest putDataObjectRequest = PutDataObjectRequest
                .builder()
                .index(ML_CONNECTOR_INDEX)
                .id(connectorId)
                .tenantId(tenantId)
                .ifSeqNo(storedConnector.getSeqNo())
                .ifPrimaryTerm(storedConnector.getPrimaryTerm())
                .overwriteIfExists(true)
                .dataObject(connector)
                .build();
            sdkClient.putDataObjectAsync(putDataObjectRequest).whenComplete((r, throwable) -> {
                if (throwable != null) {
                    Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                    if (ExceptionsHelper.status(cause) == RestStatus.CONFLICT) {
                        listener
                            .onFailure(
                                new OpenSearchStatusException(
                                    "Connector " + connectorId + " was updated concurrently. Retry the update.",
                                    RestStatus.CONFLICT,
                                    cause
                                )
                            );
                    } else {
                        listener.onFailure(cause);
                    }
                    return;
                }
                try {
                    IndexResponse indexResponse = r.indexResponse();
                    if (indexResponse == null) {
                        listener
                            .onFailure(
                                new OpenSearchStatusException("Failed to update connector " + connectorId, RestStatus.INTERNAL_SERVER_ERROR)
                            );
                        return;
                    }
                    listener
                        .onResponse(
                            new UpdateResponse(
                                indexResponse.getShardInfo(),
                                indexResponse.getShardId(),
                                indexResponse.getId(),
                                indexResponse.getSeqNo(),
                                indexResponse.getPrimaryTerm(),
                                indexResponse.getVersion(),
                                // The put is gated on the read above, so it always overwrites an existing connector.
                                // Report UPDATED: some metadata backends (DDB) report every put as CREATED.
                                DocWriteResponse.Result.UPDATED
                            )
                        );
                } catch (Exception e) {
                    listener.onFailure(e);
                }
            });
        });
    }

    private void updateUndeployedConnector(
        String connectorId,
        String tenantId,
        Consumer<ActionListener<UpdateResponse>> writeConnector,
        ActionListener<UpdateResponse> listener
    ) {
        SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
        BoolQueryBuilder boolQueryBuilder = QueryBuilders.boolQuery();
        // Exact match on the keyword subfield. An analysed match query on the `connector_id` text field splits on '-'
        // and lowercases, so any model referencing a connector id that shares a single token would block this update.
        boolQueryBuilder.must(QueryBuilders.termQuery(MLModel.CONNECTOR_ID_KEYWORD_FIELD, connectorId));
        boolQueryBuilder.must(QueryBuilders.idsQuery().addIds(mlModelManager.getAllModelIds()));
        sourceBuilder.query(boolQueryBuilder);

        SearchDataObjectRequest searchDataObjectRequest = SearchDataObjectRequest
            .builder()
            .indices(ML_MODEL_INDEX)
            .tenantId(tenantId)
            .searchSourceBuilder(sourceBuilder)
            .build();
        sdkClient.searchDataObjectAsync(searchDataObjectRequest).whenComplete((sr, st) -> {
            if (sr != null) {
                try {
                    SearchResponse searchResponse = sr.searchResponse();
                    // Parsing failure would cause NPE on next line
                    SearchHit[] searchHits = searchResponse.getHits().getHits();
                    if (searchHits.length == 0) {
                        writeConnector.accept(getUpdateResponseListener(connectorId, listener));
                    } else {
                        log.error("{} models are still using this connector, please undeploy the models first!", searchHits.length);
                        List<String> modelIds = new ArrayList<>();
                        for (SearchHit hit : searchHits) {
                            modelIds.add(hit.getId());
                        }
                        listener
                            .onFailure(
                                new OpenSearchStatusException(
                                    searchHits.length
                                        + " models are still using this connector, please undeploy the models first: "
                                        + Arrays.toString(modelIds.toArray(new String[0])),
                                    RestStatus.BAD_REQUEST
                                )
                            );
                    }
                } catch (Exception e) {
                    log.error("Failed to parse search response", e);
                    listener.onFailure(new OpenSearchStatusException("Failed to parse search response", RestStatus.INTERNAL_SERVER_ERROR));
                }
            } else {
                Exception cause = SdkClientUtils.unwrapAndConvertToException(st);
                if (ExceptionsHelper.unwrap(cause, IndexNotFoundException.class) != null) {
                    writeConnector.accept(getUpdateResponseListener(connectorId, listener));
                } else {
                    log.error("Failed to update ML connector: {}", connectorId, cause);
                    listener.onFailure(cause);
                }
            }
        });
    }

    private void handleUpdateDataObjectCompletionStage(
        UpdateDataObjectResponse r,
        Throwable throwable,
        ActionListener<UpdateResponse> updateListener
    ) {
        if (throwable != null) {
            Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
            updateListener.onFailure(cause);
        } else {
            try {
                updateListener.onResponse(r.updateResponse());
            } catch (Exception e) {
                updateListener.onFailure(e);
            }
        }
    }

    private ActionListener<UpdateResponse> getUpdateResponseListener(String connectorId, ActionListener<UpdateResponse> actionListener) {
        return ActionListener.wrap(updateResponse -> {
            if (updateResponse != null && updateResponse.getResult() != DocWriteResponse.Result.UPDATED) {
                log.error("Failed to update the connector with ID: {}", connectorId);
                actionListener.onResponse(updateResponse);
                return;
            }
            log.info("Successfully updated the connector with ID: {}", connectorId);
            actionListener.onResponse(updateResponse);
        }, exception -> {
            log.error("Failed to update ML connector with ID {}. Details: {}", connectorId, exception);
            actionListener.onFailure(exception);
        });
    }
}
