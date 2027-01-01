/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.action.model_group;

import static org.opensearch.common.xcontent.json.JsonXContent.jsonXContent;
import static org.opensearch.core.xcontent.XContentParserUtils.ensureExpectedToken;
import static org.opensearch.ml.common.CommonValue.BACKEND_ROLES_FIELD;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_RESOURCE_TYPE;
import static org.opensearch.ml.helper.ModelAccessControlHelper.shouldUseResourceAuthz;
import static org.opensearch.ml.utils.MLExceptionUtils.logException;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.LoggingDeprecationHandler;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.Strings;
import org.opensearch.core.common.util.CollectionUtils;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.MLModelGroup;
import org.opensearch.ml.common.exception.MLValidationException;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupAction;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupInput;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupRequest;
import org.opensearch.ml.common.transport.model_group.MLUpdateModelGroupResponse;
import org.opensearch.ml.helper.ModelAccessControlHelper;
import org.opensearch.ml.model.MLModelGroupManager;
import org.opensearch.ml.utils.RestActionUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.UpdateDataObjectRequest;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.search.SearchHit;
import org.opensearch.search.fetch.subphase.FetchSourceContext;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableList;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class TransportUpdateModelGroupAction extends HandledTransportAction<ActionRequest, MLUpdateModelGroupResponse> {

    private final TransportService transportService;
    private final ActionFilters actionFilters;
    private Client client;
    final SdkClient sdkClient;
    private NamedXContentRegistry xContentRegistry;
    ClusterService clusterService;

    ModelAccessControlHelper modelAccessControlHelper;
    MLModelGroupManager mlModelGroupManager;
    private final MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Inject
    public TransportUpdateModelGroupAction(
        TransportService transportService,
        ActionFilters actionFilters,
        Client client,
        SdkClient sdkClient,
        NamedXContentRegistry xContentRegistry,
        ClusterService clusterService,
        ModelAccessControlHelper modelAccessControlHelper,
        MLModelGroupManager mlModelGroupManager,
        MLFeatureEnabledSetting mlFeatureEnabledSetting
    ) {
        super(MLUpdateModelGroupAction.NAME, transportService, actionFilters, MLUpdateModelGroupRequest::new);
        this.actionFilters = actionFilters;
        this.transportService = transportService;
        this.client = client;
        this.sdkClient = sdkClient;
        this.xContentRegistry = xContentRegistry;
        this.clusterService = clusterService;
        this.modelAccessControlHelper = modelAccessControlHelper;
        this.mlModelGroupManager = mlModelGroupManager;
        this.mlFeatureEnabledSetting = mlFeatureEnabledSetting;
    }

    @Override
    protected void doExecute(Task task, ActionRequest request, ActionListener<MLUpdateModelGroupResponse> responseListener) {
        MLUpdateModelGroupRequest updateModelGroupRequest = MLUpdateModelGroupRequest.fromActionRequest(request);
        MLUpdateModelGroupInput updateModelGroupInput = updateModelGroupRequest.getUpdateModelGroupInput();
        String modelGroupId = updateModelGroupInput.getModelGroupID();
        String tenantId = updateModelGroupInput.getTenantId();
        User user = RestActionUtils.getUserContext(client);
        ActionListener<MLUpdateModelGroupResponse> listener = RestActionUtils
            .logOnSuccess(
                log,
                response -> "Model group "
                    + modelGroupId
                    + " updated: "
                    + response.getStatus()
                    + " ("
                    + RestActionUtils.actorForLog(user)
                    + ", "
                    + RestActionUtils.fieldNamesForLog(updateModelGroupInput)
                    + ")",
                responseListener
            );
        if (!TenantAwareHelper.validateTenantId(mlFeatureEnabledSetting, tenantId, listener)) {
            return;
        }
        FetchSourceContext fetchSourceContext = new FetchSourceContext(true, Strings.EMPTY_ARRAY, Strings.EMPTY_ARRAY);
        GetDataObjectRequest getDataObjectRequest = GetDataObjectRequest
            .builder()
            .index(ML_MODEL_GROUP_INDEX)
            .id(modelGroupId)
            .tenantId(tenantId)
            .fetchSourceContext(fetchSourceContext)
            .build();
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<MLUpdateModelGroupResponse> wrappedListener = ActionListener.runBefore(listener, context::restore);

            sdkClient.getDataObjectAsync(getDataObjectRequest).whenComplete((r, throwable) -> {
                log.debug("Completed Get Model group Request, id:{}", modelGroupId);
                if (throwable != null) {
                    Exception cause = SdkClientUtils.unwrapAndConvertToException(throwable);
                    if (ExceptionsHelper.unwrap(cause, IndexNotFoundException.class) != null) {
                        log.error("Failed to get model group index", cause);
                        wrappedListener.onFailure(new OpenSearchStatusException("Failed to find model group", RestStatus.NOT_FOUND));
                    } else {
                        log.error("Failed to get ML group {}", modelGroupId, cause);
                        wrappedListener.onFailure(cause);
                    }
                } else {
                    try {
                        GetResponse gr = r.getResponse();
                        if (gr != null && gr.isExists()) {
                            try (
                                XContentParser parser = jsonXContent
                                    .createParser(xContentRegistry, LoggingDeprecationHandler.INSTANCE, gr.getSourceAsString())
                            ) {
                                ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                                MLModelGroup mlModelGroup = MLModelGroup.parse(parser);
                                if (TenantAwareHelper
                                    .validateTenantResource(
                                        mlFeatureEnabledSetting,
                                        tenantId,
                                        mlModelGroup.getTenantId(),
                                        wrappedListener
                                    )) {
                                    // NOTE all sharing and revoking must happen through share API exposed by security plugin
                                    // client == null -> feature is disabled, follow old route
                                    if (!shouldUseResourceAuthz(ML_MODEL_GROUP_RESOURCE_TYPE)) {
                                        // TODO: At some point, this call must be replaced by the one above, (i.e. no user info to
                                        // be stored in model-group index)
                                        if (modelAccessControlHelper.isSecurityEnabledAndModelAccessControlEnabled(user)) {
                                            validateRequestForAccessControl(updateModelGroupInput, user, mlModelGroup);
                                        } else {
                                            validateSecurityDisabledOrModelAccessControlDisabled(updateModelGroupInput);
                                        }

                                    }
                                    // For backwards compatibility we still allow storing backend_roles
                                    // data in ml_model_group
                                    // index
                                    updateModelGroup(modelGroupId, r.source(), updateModelGroupInput, wrappedListener, user);

                                }
                            } catch (Exception e) {
                                log.error("Failed to parse ml connector {}", r.id(), e);
                                wrappedListener.onFailure(e);
                            }
                        } else {
                            wrappedListener
                                .onFailure(
                                    new OpenSearchStatusException(
                                        "Failed to find model group with the provided model group id: " + modelGroupId,
                                        RestStatus.NOT_FOUND
                                    )
                                );
                        }
                    } catch (Exception e) {
                        wrappedListener.onFailure(e);
                    }
                }
            });
        } catch (Exception e) {
            logException("Failed to Update model group", e, log);
            listener.onFailure(e);
        }
    }

    private void updateModelGroup(
        String modelGroupId,
        Map<String, Object> source,
        MLUpdateModelGroupInput updateModelGroupInput,
        ActionListener<MLUpdateModelGroupResponse> listener,
        User user
    ) {
        String modelGroupName = (String) source.get(MLModelGroup.MODEL_GROUP_NAME_FIELD);
        // Write only the fields this update changes. Writing back the whole stored group would also write the
        // latest_version that was read, undoing any model registered in the group since then.
        Map<String, Object> updatedFields = new HashMap<>();
        if (updateModelGroupInput.getModelAccessMode() != null) {
            updatedFields.put(MLModelGroup.ACCESS, updateModelGroupInput.getModelAccessMode().getValue());
            if (AccessMode.RESTRICTED != updateModelGroupInput.getModelAccessMode()) {
                updatedFields.put(BACKEND_ROLES_FIELD, ImmutableList.of());
            }
        } else if (updateModelGroupInput.getBackendRoles() != null
            || Boolean.TRUE.equals(updateModelGroupInput.getIsAddAllBackendRoles())) {
            updatedFields.put(MLModelGroup.ACCESS, AccessMode.RESTRICTED.getValue());
        }
        if (updateModelGroupInput.getBackendRoles() != null) {
            updatedFields.put(BACKEND_ROLES_FIELD, updateModelGroupInput.getBackendRoles());
        }
        if (Boolean.TRUE.equals(updateModelGroupInput.getIsAddAllBackendRoles())) {
            updatedFields.put(BACKEND_ROLES_FIELD, user.getBackendRoles());
        }
        if (StringUtils.isNotBlank(updateModelGroupInput.getDescription())) {
            updatedFields.put(MLModelGroup.DESCRIPTION_FIELD, updateModelGroupInput.getDescription());
        }
        if (StringUtils.isNotBlank(updateModelGroupInput.getName()) && !updateModelGroupInput.getName().equals(modelGroupName)) {
            mlModelGroupManager
                .validateUniqueModelGroupName(
                    updateModelGroupInput.getName(),
                    updateModelGroupInput.getTenantId(),
                    ActionListener.wrap(modelGroups -> {
                        if (modelGroups != null
                            && modelGroups.getHits().getTotalHits() != null
                            && modelGroups.getHits().getTotalHits().value() != 0) {
                            for (SearchHit documentFields : modelGroups.getHits()) {
                                String id = documentFields.getId();
                                listener
                                    .onFailure(
                                        new IllegalArgumentException(
                                            "The name you provided is already being used by another model with ID: "
                                                + id
                                                + ". Please provide a different name"
                                        )
                                    );
                            }
                        } else {
                            updatedFields.put(MLModelGroup.MODEL_GROUP_NAME_FIELD, updateModelGroupInput.getName());
                            updateModelGroup(modelGroupId, updateModelGroupInput.getTenantId(), updatedFields, listener);
                        }
                    }, e -> {
                        log.error("Failed to search model group index", e);
                        listener.onFailure(e);
                    })
                );
        } else {
            updateModelGroup(modelGroupId, updateModelGroupInput.getTenantId(), updatedFields, listener);
        }
    }

    private void updateModelGroup(
        String modelGroupId,
        String tenantId,
        Map<String, Object> updatedFields,
        ActionListener<MLUpdateModelGroupResponse> listener
    ) {
        updatedFields.put(MLModelGroup.LAST_UPDATED_TIME_FIELD, Instant.now().toEpochMilli());
        UpdateDataObjectRequest updateDataObjectRequest = UpdateDataObjectRequest
            .builder()
            .index(ML_MODEL_GROUP_INDEX)
            .id(modelGroupId)
            .tenantId(tenantId)
            .dataObject(updatedFields)
            .build();
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<MLUpdateModelGroupResponse> wrappedListener = ActionListener.runBefore(listener, context::restore);
            sdkClient.updateDataObjectAsync(updateDataObjectRequest).whenComplete((ur, ut) -> {
                if (ut == null) {
                    wrappedListener.onResponse(new MLUpdateModelGroupResponse("Updated"));
                } else {
                    Exception e = SdkClientUtils.unwrapAndConvertToException(ut);
                    log.error("Failed to update model group {}", modelGroupId, e);
                    wrappedListener.onFailure(new MLValidationException("Failed to update Model Group"));
                }
            });
        } catch (Exception e) {
            logException("Failed to Update model group ", e, log);
            listener.onFailure(e);
        }
    }

    private void validateRequestForAccessControl(MLUpdateModelGroupInput input, User user, MLModelGroup mlModelGroup) {
        if (hasAccessControlChange(input)) {
            if (!modelAccessControlHelper.isOwner(mlModelGroup.getOwner(), user) && !modelAccessControlHelper.isAdmin(user)) {
                throw new OpenSearchStatusException("Only owner or admin can update access control data.", RestStatus.FORBIDDEN);
            }
        }
        if (!modelAccessControlHelper.isAdmin(user)
            && !modelAccessControlHelper.isOwner(mlModelGroup.getOwner(), user)
            && !modelAccessControlHelper.isUserHasBackendRole(user, mlModelGroup)) {
            throw new OpenSearchStatusException("You don't have permission to update this model group.", RestStatus.FORBIDDEN);
        } else if (modelAccessControlHelper.isOwner(mlModelGroup.getOwner(), user)
            && !modelAccessControlHelper.isAdmin(user)
            && !modelAccessControlHelper.isOwnerStillHasPermission(user, mlModelGroup)) {
            throw new OpenSearchStatusException(
                "You don't have the specified backend role to update this model group. For more information, contact your administrator.",
                RestStatus.FORBIDDEN
            );
        }
        AccessMode accessMode = input.getModelAccessMode();
        if ((AccessMode.PUBLIC == accessMode || AccessMode.PRIVATE == accessMode)
            && (!CollectionUtils.isEmpty(input.getBackendRoles()) || Boolean.TRUE.equals(input.getIsAddAllBackendRoles()))) {
            throw new IllegalArgumentException("You can specify backend roles only for a model group with the restricted access mode.");
        } else if (accessMode == null || AccessMode.RESTRICTED == accessMode) {
            if (modelAccessControlHelper.isAdmin(user) && Boolean.TRUE.equals(input.getIsAddAllBackendRoles())) {
                throw new IllegalArgumentException("Admin users cannot add all backend roles to a model group.");
            }
            if (Boolean.TRUE.equals(input.getIsAddAllBackendRoles()) && CollectionUtils.isEmpty(user.getBackendRoles())) {
                throw new IllegalArgumentException("You don't have any backend roles.");
            }
            if (CollectionUtils.isEmpty(input.getBackendRoles()) && Boolean.FALSE.equals(input.getIsAddAllBackendRoles())) {
                throw new IllegalArgumentException("You have to specify backend roles when add all backend roles is set to false.");
            }
            if (!CollectionUtils.isEmpty(input.getBackendRoles()) && Boolean.TRUE.equals(input.getIsAddAllBackendRoles())) {
                throw new IllegalArgumentException("You cannot specify backend roles and add all backend roles at the same time.");
            }
            if (AccessMode.RESTRICTED == accessMode
                && CollectionUtils.isEmpty(input.getBackendRoles())
                && !Boolean.TRUE.equals(input.getIsAddAllBackendRoles())) {
                throw new IllegalArgumentException(
                    "You must specify one or more backend roles or add all backend roles to register a restricted model group."
                );
            }
            if (!modelAccessControlHelper.isAdmin(user)
                && !CollectionUtils.isEmpty(input.getBackendRoles())
                && !new HashSet<>(user.getBackendRoles()).containsAll(input.getBackendRoles())) {
                throw new IllegalArgumentException("You don't have the backend roles specified.");
            }
        }
    }

    private boolean hasAccessControlChange(MLUpdateModelGroupInput input) {
        return input.getModelAccessMode() != null || input.getIsAddAllBackendRoles() != null || input.getBackendRoles() != null;
    }

    private void validateSecurityDisabledOrModelAccessControlDisabled(MLUpdateModelGroupInput input) {
        if (input.getModelAccessMode() != null
            || input.getIsAddAllBackendRoles() != null
            || !CollectionUtils.isEmpty(input.getBackendRoles())) {
            throw new IllegalArgumentException(
                "You cannot specify model access control parameters because the Security plugin or model access control is disabled on your cluster."
            );
        }
    }

}
