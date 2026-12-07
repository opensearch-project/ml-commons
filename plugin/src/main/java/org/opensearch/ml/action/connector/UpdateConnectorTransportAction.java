/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.connector;

import static org.opensearch.ml.common.CommonValue.ML_CONNECTOR_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.settings.MLCommonsSettings.ML_COMMONS_TRUSTED_CONNECTOR_ENDPOINTS_REGEX;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.client.Client;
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
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.transport.connector.MLCreateConnectorInput;
import org.opensearch.ml.common.transport.connector.MLUpdateConnectorAction;
import org.opensearch.ml.common.transport.connector.MLUpdateConnectorRequest;
import org.opensearch.ml.engine.MLEngine;
import org.opensearch.ml.helper.ConnectorAccessControlHelper;
import org.opensearch.ml.model.MLModelManager;
import org.opensearch.ml.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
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

import lombok.AccessLevel;
import lombok.experimental.FieldDefaults;
import lombok.extern.log4j.Log4j2;

@Log4j2
@FieldDefaults(level = AccessLevel.PRIVATE)
public class UpdateConnectorTransportAction extends HandledTransportAction<ActionRequest, UpdateResponse> {
    final Client client;
    final SdkClient sdkClient;

    final ConnectorAccessControlHelper connectorAccessControlHelper;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;
    final MLModelManager mlModelManager;
    final MLEngine mlEngine;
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
        MLFeatureEnabledSetting mlFeatureEnabledSetting
    ) {
        super(MLUpdateConnectorAction.NAME, transportService, actionFilters, MLUpdateConnectorRequest::new);
        this.client = client;
        this.sdkClient = sdkClient;
        this.connectorAccessControlHelper = connectorAccessControlHelper;
        this.mlModelManager = mlModelManager;
        this.mlEngine = mlEngine;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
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
                    if (TenantAwareHelper.validateTenantResource(mlFeatureEnabledSetting, tenantId, connector.getTenantId(), listener)) {
                        boolean hasPermission = connectorAccessControlHelper.validateConnectorAccess(client, connector);
                        if (hasPermission) {
                            validateAccessControlUpdate(mlCreateConnectorInput, connector, user);
                            connector.update(mlUpdateConnectorAction.getUpdateContent(), mlEngine::encrypt);
                            connector.validateConnectorURL(trustedConnectorEndpointsRegex);
                            connector.setLastUpdateTime(Instant.now());
                            UpdateDataObjectRequest updateDataObjectRequest = UpdateDataObjectRequest
                                .builder()
                                .index(ML_CONNECTOR_INDEX)
                                .id(connectorId)
                                .tenantId(tenantId)
                                .dataObject(connector)
                                .build();
                            try (ThreadContext.StoredContext innerContext = client.threadPool().getThreadContext().stashContext()) {
                                updateUndeployedConnector(
                                    connectorId,
                                    updateDataObjectRequest,
                                    ActionListener.runBefore(listener, innerContext::restore)
                                );
                            }
                        } else {
                            listener
                                .onFailure(
                                    new IllegalArgumentException(
                                        "You don't have permission to update the connector, connector id: " + connectorId
                                    )
                                );
                        }
                    }
                }, exception -> {
                    log.error("Permission denied: Unable to update the connector with ID {}. Details: {}", connectorId, exception);
                    listener.onFailure(exception);
                }));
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

    private void updateUndeployedConnector(
        String connectorId,
        UpdateDataObjectRequest updateDataObjectRequest,
        ActionListener<UpdateResponse> listener
    ) {
        SearchSourceBuilder sourceBuilder = new SearchSourceBuilder();
        BoolQueryBuilder boolQueryBuilder = QueryBuilders.boolQuery();
        boolQueryBuilder.must(QueryBuilders.matchQuery(MLModel.CONNECTOR_ID_FIELD, connectorId));
        boolQueryBuilder.must(QueryBuilders.idsQuery().addIds(mlModelManager.getAllModelIds()));
        sourceBuilder.query(boolQueryBuilder);

        SearchDataObjectRequest searchDataObjectRequest = SearchDataObjectRequest
            .builder()
            .indices(ML_MODEL_INDEX)
            .tenantId(updateDataObjectRequest.tenantId())
            .searchSourceBuilder(sourceBuilder)
            .build();
        sdkClient.searchDataObjectAsync(searchDataObjectRequest).whenComplete((sr, st) -> {
            if (sr != null) {
                try {
                    SearchResponse searchResponse = SearchResponse.fromXContent(sr.parser());
                    SearchHit[] searchHits = searchResponse.getHits().getHits();
                    if (searchHits.length == 0) {
                        sdkClient.updateDataObjectAsync(updateDataObjectRequest).whenComplete((r, throwable) -> {
                            handleUpdateDataObjectCompletionStage(r, throwable, getUpdateResponseListener(connectorId, listener));
                        });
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
                    sdkClient.updateDataObjectAsync(updateDataObjectRequest).whenComplete((r, throwable) -> {
                        handleUpdateDataObjectCompletionStage(r, throwable, getUpdateResponseListener(connectorId, listener));
                    });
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
                UpdateResponse updateResponse = r.parser() == null ? null : UpdateResponse.fromXContent(r.parser());
                updateListener.onResponse(updateResponse);
            } catch (IOException e) {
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
