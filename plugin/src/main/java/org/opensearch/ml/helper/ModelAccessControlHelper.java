/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.helper;

import static org.opensearch.common.xcontent.json.JsonXContent.jsonXContent;
import static org.opensearch.core.xcontent.XContentParserUtils.ensureExpectedToken;
import static org.opensearch.ml.common.CommonValue.BACKEND_ROLES_FIELD;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_GROUP_RESOURCE_TYPE;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_INDEX;
import static org.opensearch.ml.common.CommonValue.ML_MODEL_RESOURCE_TYPE;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.apache.lucene.search.join.ScoreMode;
import org.opensearch.ExceptionsHelper;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.get.GetRequest;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.LoggingDeprecationHandler;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.util.CollectionUtils;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.ExistsQueryBuilder;
import org.opensearch.index.query.IdsQueryBuilder;
import org.opensearch.index.query.MatchAllQueryBuilder;
import org.opensearch.index.query.MatchPhraseQueryBuilder;
import org.opensearch.index.query.MatchQueryBuilder;
import org.opensearch.index.query.NestedQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.query.RangeQueryBuilder;
import org.opensearch.index.query.TermQueryBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.MLModelGroup;
import org.opensearch.ml.common.ResourceSharingClientAccessor;
import org.opensearch.ml.common.exception.MLResourceNotFoundException;
import org.opensearch.ml.common.exception.MLValidationException;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.utils.MLNodeUtils;
import org.opensearch.ml.utils.TenantAwareHelper;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.common.SdkClientUtils;
import org.opensearch.search.SearchHit;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableList;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class ModelAccessControlHelper {

    private volatile Boolean modelAccessControlEnabled;

    public ModelAccessControlHelper(ClusterService clusterService, Settings settings) {
        modelAccessControlEnabled = ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED.get(settings);
        clusterService
            .getClusterSettings()
            .addSettingsUpdateConsumer(ML_COMMONS_MODEL_ACCESS_CONTROL_ENABLED, it -> modelAccessControlEnabled = it);
    }

    public boolean modelAccessControlEnabled() {
        return modelAccessControlEnabled;
    }

    private static final List<Class<?>> SUPPORTED_QUERY_TYPES = ImmutableList
        .of(
            IdsQueryBuilder.class,
            MatchQueryBuilder.class,
            MatchAllQueryBuilder.class,
            MatchPhraseQueryBuilder.class,
            TermQueryBuilder.class,
            TermsQueryBuilder.class,
            ExistsQueryBuilder.class,
            RangeQueryBuilder.class
        );

    /**
     * Authorizes an action on an existing model.
     * <p>
     * When {@code ml-model} is a protected resource type, the model's own sharing record is the authority. The
     * provider declares the model group as the model's parent, so a group-level share still grants access through
     * inheritance - a group share is not lost by moving to per-model authorization. Clusters that have not protected
     * models fall back to the model-group check, which is the pre-resource-sharing behavior.
     * <p>
     * Creating a model is not covered here: there is no model to authorize against yet, so registration authorizes
     * write access on the destination group instead.
     * <p>
     * <b>When model-group-derived access is removed</b> (gated on ml-commons issue 5107), this method collapses. {@code modelGroupId} and
     * {@code client} exist only to fetch and evaluate the group document, so both go, along with
     * {@code mlFeatureEnabledSetting}, {@code tenantId} and {@code sdkClient} on the overload below - which exists
     * solely because the group lookup needs them. The two overloads become one
     * {@code validateModelAccess(user, modelId, action, listener)}. Three things have to be decided rather than
     * inherited when that happens:
     * <ul>
     *   <li>the else-branch has to say directly that no security plugin or an unprotected type means no per-resource
     *       authorization. Today that outcome comes from {@code validateModelGroupAccess} returning true when
     *       {@code isSecurityEnabledAndModelAccessControlEnabled} is false, and that method will be gone.</li>
     *   <li>the overload's multi-tenancy short-circuit returns true outright on the assumption that tenancy is the
     *       access control. That is a group-path assumption; whether tenant isolation supersedes per-model sharing or
     *       composes with it needs an explicit answer before the branch is kept or dropped.</li>
     *   <li>dropping the {@code ml-model-group} registration removes {@code parentType} from the model provider, and
     *       with it the inheritance that lets a group-level share grant model access. Group shares must be
     *       materialized onto models first, or access silently narrows at upgrade - the same dependency as the
     *       migration work in opensearch-project/security issues 6525 and 6526.</li>
     * </ul>
     * GA on its own changes nothing here: resource sharing stays opt-in per cluster, and the security plugin can be
     * absent, so the branch itself is still needed.
     */
    public void validateModelAccess(
        User user,
        String modelId,
        String modelGroupId,
        String action,
        Client client,
        ActionListener<Boolean> listener
    ) {
        if (shouldUseResourceAuthz(ML_MODEL_RESOURCE_TYPE)) {
            verifyResourceAccess(user, modelId, ML_MODEL_RESOURCE_TYPE, action, listener);
            return;
        }
        validateModelGroupAccess(user, modelGroupId, action, client, listener);
    }

    /**
     * SdkClient-aware variant of {@link #validateModelAccess(User, String, String, String, Client, ActionListener)}.
     * Its extra parameters serve the model-group fallback only; see that method for what happens to this overload when
     * model-group-derived access is removed.
     */
    public void validateModelAccess(
        User user,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        String tenantId,
        String modelId,
        String modelGroupId,
        String action,
        Client client,
        SdkClient sdkClient,
        ActionListener<Boolean> listener
    ) {
        if (shouldUseResourceAuthz(ML_MODEL_RESOURCE_TYPE)) {
            verifyResourceAccess(user, modelId, ML_MODEL_RESOURCE_TYPE, action, listener);
            return;
        }
        validateModelGroupAccess(user, mlFeatureEnabledSetting, tenantId, modelGroupId, action, client, sdkClient, listener);
    }

    /**
     * Single place that turns a resource-sharing verdict into either {@code true} or a 403, so the message and the
     * fail-closed behavior are identical for every resource type and call site.
     */
    private void verifyResourceAccess(User user, String resourceId, String resourceType, String action, ActionListener<Boolean> listener) {
        var resourceSharingClient = ResourceSharingClientAccessor.getInstance().getResourceSharingClient();
        resourceSharingClient.verifyAccess(resourceId, resourceType, action, ActionListener.wrap(isAuthorized -> {
            if (!isAuthorized) {
                listener
                    .onFailure(
                        new OpenSearchStatusException(
                            "User "
                                + (user == null ? "" : user.getName())
                                + " is not authorized to perform action "
                                + action
                                + " on "
                                + resourceType
                                + " id: "
                                + resourceId,
                            RestStatus.FORBIDDEN
                        )
                    );
                return;
            }
            listener.onResponse(true);
        }, listener::onFailure));
    }

    /**
     * Authorizes adding a model version to an existing model group.
     * <p>
     * When {@code ml-model} is protected, a group is not a resource: the caller needs {@code action} on the group's
     * latest version, and an empty group is open to its owner, or to every caller when the group records no owner.
     * Otherwise the model-group check applies.
     *
     * @param modelGroupId the group to add the version to, or {@code null} for a new group
     * @param action       the register action, which the latest version's access level must include
     */
    public void validateRegisterIntoGroup(User user, String modelGroupId, String action, Client client, ActionListener<Boolean> listener) {
        if (modelGroupId == null || !shouldUseResourceAuthz(ML_MODEL_RESOURCE_TYPE)) {
            validateModelGroupAccess(user, modelGroupId, action, client, listener);
            return;
        }
        validateRegisterIntoProtectedGroup(user, modelGroupId, action, client, listener);
    }

    /**
     * SdkClient-aware variant of {@link #validateRegisterIntoGroup(User, String, String, Client, ActionListener)}; its
     * extra parameters serve the model-group check only.
     */
    public void validateRegisterIntoGroup(
        User user,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        String tenantId,
        String modelGroupId,
        String action,
        Client client,
        SdkClient sdkClient,
        ActionListener<Boolean> listener
    ) {
        if (modelGroupId == null || !shouldUseResourceAuthz(ML_MODEL_RESOURCE_TYPE)) {
            validateModelGroupAccess(user, mlFeatureEnabledSetting, tenantId, modelGroupId, action, client, sdkClient, listener);
            return;
        }
        validateRegisterIntoProtectedGroup(user, modelGroupId, action, client, listener);
    }

    private void validateRegisterIntoProtectedGroup(
        User user,
        String modelGroupId,
        String action,
        Client client,
        ActionListener<Boolean> listener
    ) {
        SearchRequest latestVersion = new SearchRequest(ML_MODEL_INDEX)
            .source(
                new SearchSourceBuilder()
                    .query(
                        QueryBuilders
                            .boolQuery()
                            .filter(QueryBuilders.termQuery(MLModel.MODEL_GROUP_ID_FIELD, modelGroupId))
                            .mustNot(QueryBuilders.existsQuery(MLModel.CHUNK_NUMBER_FIELD))
                    )
                    .sort(MLModel.CREATED_TIME_FIELD, SortOrder.DESC)
                    .size(1)
                    .fetchSource(false)
            );
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<SearchHit> latest = ActionListener.runBefore(ActionListener.wrap(hit -> {
                if (hit != null) {
                    verifyResourceAccess(user, hit.getId(), ML_MODEL_RESOURCE_TYPE, action, listener);
                } else {
                    // An empty group has no version to share access through
                    validateGroupOwner(user, modelGroupId, client, listener);
                }
            }, listener::onFailure), context::restore);
            client.search(latestVersion, ActionListener.wrap(response -> {
                SearchHit[] hits = response.getHits().getHits();
                latest.onResponse(hits.length == 0 ? null : hits[0]);
            }, e -> {
                if (e instanceof IndexNotFoundException) {
                    latest.onResponse(null);
                } else {
                    latest.onFailure(e);
                }
            }));
        } catch (Exception e) {
            listener.onFailure(e);
        }
    }

    /**
     * Allows the owner of a model group, or an admin, to act on it while {@code ml-model} is protected and the group is
     * not a resource. A group that records no owner is open to every caller.
     *
     * @param listener {@code true} when allowed, else a 403
     */
    public void validateGroupOwner(User user, String modelGroupId, Client client, ActionListener<Boolean> listener) {
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<Boolean> restoring = ActionListener.runBefore(listener, context::restore);
            client.get(new GetRequest(ML_MODEL_GROUP_INDEX).id(modelGroupId), ActionListener.wrap(response -> {
                if (response == null || !response.isExists()) {
                    restoring.onFailure(new MLResourceNotFoundException("Fail to find model group"));
                    return;
                }
                MLModelGroup group;
                try (
                    XContentParser parser = MLNodeUtils
                        .createXContentParserFromRegistry(NamedXContentRegistry.EMPTY, response.getSourceAsBytesRef())
                ) {
                    ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                    group = MLModelGroup.parse(parser);
                }
                if (isGroupOwnerOrAdmin(user, group)) {
                    restoring.onResponse(true);
                    return;
                }
                restoring.onFailure(notGroupOwner(user, modelGroupId));
            },
                e -> restoring
                    .onFailure(e instanceof IndexNotFoundException ? new MLResourceNotFoundException("Fail to find model group") : e)
            ));
        } catch (Exception e) {
            listener.onFailure(e);
        }
    }

    // TODO Eventually remove this when all usages of it have been migrated to the SdkClient version
    public void validateModelGroupAccess(User user, String modelGroupId, String action, Client client, ActionListener<Boolean> listener) {
        if (modelGroupId == null) {
            listener.onResponse(true);
            return;
        }
        if (shouldUseResourceAuthz(ML_MODEL_GROUP_RESOURCE_TYPE)) {
            var resourceSharingClient = ResourceSharingClientAccessor.getInstance().getResourceSharingClient();
            resourceSharingClient.verifyAccess(modelGroupId, ML_MODEL_GROUP_RESOURCE_TYPE, action, ActionListener.wrap(isAuthorized -> {
                if (!isAuthorized) {
                    listener
                        .onFailure(
                            new OpenSearchStatusException(
                                "User "
                                    + user.getName()
                                    + " is not authorized to perform action "
                                    + action
                                    + " on ml-model-group id: "
                                    + modelGroupId,
                                RestStatus.FORBIDDEN
                            )
                        );
                    return;
                }
                listener.onResponse(true);
            }, listener::onFailure));
            return;
        }
        if (isAdmin(user) || !isSecurityEnabledAndModelAccessControlEnabled(user)) {
            listener.onResponse(true);
            return;
        }

        GetRequest getModelGroupRequest = new GetRequest(ML_MODEL_GROUP_INDEX).id(modelGroupId);

        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<Boolean> wrappedListener = ActionListener.runBefore(listener, context::restore);
            client.get(getModelGroupRequest, ActionListener.wrap(r -> {
                if (r != null && r.isExists()) {
                    try (
                        XContentParser parser = MLNodeUtils
                            .createXContentParserFromRegistry(NamedXContentRegistry.EMPTY, r.getSourceAsBytesRef())
                    ) {
                        ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                        MLModelGroup mlModelGroup = MLModelGroup.parse(parser);
                        checkModelGroupPermission(mlModelGroup, user, wrappedListener);
                    } catch (Exception e) {
                        log.error("Failed to parse ml model group");
                        wrappedListener.onFailure(e);
                    }
                } else {
                    wrappedListener.onFailure(new MLResourceNotFoundException("Fail to find model group"));
                }
            }, e -> {
                if (e instanceof IndexNotFoundException) {
                    wrappedListener.onFailure(new MLResourceNotFoundException("Fail to find model group"));
                } else {
                    log.error("Fail to get model group", e);
                    wrappedListener.onFailure(new MLValidationException("Fail to get model group"));
                }
            }));
        } catch (Exception e) {
            log.error("Failed to validate Access", e);
            listener.onFailure(e);
        }
    }

    public void validateModelGroupAccess(
        User user,
        MLFeatureEnabledSetting mlFeatureEnabledSetting,
        String tenantId,
        String modelGroupId,
        String action,
        Client client,
        SdkClient sdkClient,
        ActionListener<Boolean> listener
    ) {
        if (modelGroupId == null) {
            listener.onResponse(true);
            return;
        }
        if (shouldUseResourceAuthz(ML_MODEL_GROUP_RESOURCE_TYPE)) {
            var resourceSharingClient = ResourceSharingClientAccessor.getInstance().getResourceSharingClient();
            resourceSharingClient.verifyAccess(modelGroupId, ML_MODEL_GROUP_RESOURCE_TYPE, action, ActionListener.wrap(isAuthorized -> {
                if (!isAuthorized) {
                    listener
                        .onFailure(
                            new OpenSearchStatusException(
                                "User "
                                    + user.getName()
                                    + " is not authorized to perform action "
                                    + action
                                    + " on ml-model-group id: "
                                    + modelGroupId,
                                RestStatus.FORBIDDEN
                            )
                        );
                    return;
                }
                listener.onResponse(true);
            }, listener::onFailure));
            return;
        }

        if (mlFeatureEnabledSetting.isMultiTenancyEnabled()) {
            listener.onResponse(true);  // Multi-tenancy handles access control
            return;
        }

        if (isAdmin(user) || !isSecurityEnabledAndModelAccessControlEnabled(user)) {
            listener.onResponse(true);  // Admin or security disabled
            return;
        }
        GetDataObjectRequest getModelGroupRequest = GetDataObjectRequest
            .builder()
            .index(ML_MODEL_GROUP_INDEX)
            .id(modelGroupId)
            .tenantId(tenantId)
            .build();
        try (ThreadContext.StoredContext context = client.threadPool().getThreadContext().stashContext()) {
            ActionListener<Boolean> wrappedListener = ActionListener.runBefore(listener, context::restore);
            sdkClient.getDataObjectAsync(getModelGroupRequest).whenComplete((r, throwable) -> {
                if (throwable == null) {
                    try {
                        GetResponse gr = r.getResponse();
                        if (gr != null && gr.isExists()) {
                            try (
                                XContentParser parser = jsonXContent
                                    .createParser(NamedXContentRegistry.EMPTY, LoggingDeprecationHandler.INSTANCE, gr.getSourceAsString())
                            ) {
                                ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.nextToken(), parser);
                                MLModelGroup mlModelGroup = MLModelGroup.parse(parser);
                                if (TenantAwareHelper
                                    .validateTenantResource(mlFeatureEnabledSetting, tenantId, mlModelGroup.getTenantId(), listener)) {
                                    if (isAdmin(user) || !isSecurityEnabledAndModelAccessControlEnabled(user)) {
                                        listener.onResponse(true);
                                        return;
                                    }
                                    checkModelGroupPermission(mlModelGroup, user, wrappedListener);
                                }
                            } catch (Exception e) {
                                log.error("Failed to parse ml model group");
                                wrappedListener.onFailure(e);
                            }
                        } else {
                            wrappedListener.onFailure(new MLResourceNotFoundException("Fail to find model group"));
                        }
                    } catch (Exception e) {
                        listener.onFailure(e);
                    }
                } else {
                    Exception e = SdkClientUtils.unwrapAndConvertToException(throwable);
                    if (ExceptionsHelper.unwrap(e, IndexNotFoundException.class) != null) {
                        wrappedListener.onFailure(new MLResourceNotFoundException("Fail to find model group"));
                    } else {
                        log.error("Fail to get model group", e);
                        wrappedListener.onFailure(new MLValidationException("Fail to get model group"));
                    }
                }
            });
        } catch (Exception e) {
            log.error("Failed to validate Access", e);
            listener.onFailure(e);
        }
    }

    public void checkModelGroupPermission(MLModelGroup mlModelGroup, User user, ActionListener<Boolean> wrappedListener) {
        // A model group created before access control was enabled has no owner. It defaults to public only
        // while its access mode is unset or public; an explicitly set private/restricted mode is enforced.
        AccessMode modelAccessMode = mlModelGroup.getAccess() == null ? AccessMode.PUBLIC : AccessMode.from(mlModelGroup.getAccess());
        switch (modelAccessMode) {
            case RESTRICTED:
                if (mlModelGroup.getBackendRoles() == null || mlModelGroup.getBackendRoles().isEmpty()) {
                    throw new IllegalStateException("Backend roles shouldn't be null");
                } else {
                    wrappedListener
                        .onResponse(
                            Optional
                                .ofNullable(user.getBackendRoles())
                                .orElse(Collections.emptyList())
                                .stream()
                                .anyMatch(mlModelGroup.getBackendRoles()::contains)
                        );
                }
                break;
            case PRIVATE:
                // isOwner returns false when the owner is null, so an owner-less private group is admin-only
                // (admins are allowed before this method is called).
                wrappedListener.onResponse(isOwner(mlModelGroup.getOwner(), user));
                break;
            default: // PUBLIC
                wrappedListener.onResponse(true);
        }
    }

    /**
     * Checks whether to utilize new ResourceAuthz
     * @param resourceType for which to decide whether to use resource authz
     * @return true if the resource-sharing feature is enabled, false otherwise.
     */
    public static boolean shouldUseResourceAuthz(String resourceType) {
        var client = ResourceSharingClientAccessor.getInstance().getResourceSharingClient();
        return client != null && client.isFeatureEnabledForType(resourceType);
    }

    public boolean skipModelAccessControl(User user) {
        // Case 1: user == null when 1. Security is disabled. 2. When user is super-admin
        // Case 2: If Security is enabled and filter is disabled, proceed with search as
        // user is already authenticated to hit this API.
        // case 3: user is admin which means we don't have to check backend role filtering
        return user == null || !modelAccessControlEnabled || isAdmin(user);
    }

    public boolean isSecurityEnabledAndModelAccessControlEnabled(User user) {
        return user != null && modelAccessControlEnabled;
    }

    /** Whether {@code user} owns {@code group} or is an admin; a group that records no owner is open to every caller. */
    public boolean isGroupOwnerOrAdmin(User user, MLModelGroup group) {
        return group.getOwner() == null || isAdmin(user) || isOwner(group.getOwner(), user);
    }

    /** The 403 for a caller who is neither the owner of the group nor an admin. */
    public static OpenSearchStatusException notGroupOwner(User user, String modelGroupId) {
        return new OpenSearchStatusException(
            "User " + (user == null ? "" : user.getName()) + " is not the owner of ml-model-group id: " + modelGroupId,
            RestStatus.FORBIDDEN
        );
    }

    public boolean isAdmin(User user) {
        if (user == null) {
            return false;
        }
        if (CollectionUtils.isEmpty(user.getRoles())) {
            return false;
        }
        return user.getRoles().contains("all_access");
    }

    public boolean isOwner(User owner, User user) {
        if (user == null || owner == null) {
            return false;
        }
        return owner.getName().equals(user.getName());
    }

    public boolean isUserHasBackendRole(User user, MLModelGroup mlModelGroup) {
        AccessMode modelAccessMode = AccessMode.from(mlModelGroup.getAccess());
        if (AccessMode.PUBLIC == modelAccessMode)
            return true;
        if (AccessMode.PRIVATE == modelAccessMode)
            return false;
        return user.getBackendRoles() != null
            && mlModelGroup.getBackendRoles() != null
            && mlModelGroup.getBackendRoles().stream().anyMatch(x -> user.getBackendRoles().contains(x));
    }

    public boolean isOwnerStillHasPermission(User user, MLModelGroup mlModelGroup) {
        // when security plugin is disabled, or model access control not enabled, the model is a public model and anyone has permission to
        // it.
        if (!isSecurityEnabledAndModelAccessControlEnabled(user))
            return true;
        AccessMode access = AccessMode.from(mlModelGroup.getAccess());
        if (AccessMode.PUBLIC == access) {
            return true;
        } else if (AccessMode.PRIVATE == access) {
            return isOwner(user, mlModelGroup.getOwner());
        } else if (AccessMode.RESTRICTED == access) {
            if (CollectionUtils.isEmpty(mlModelGroup.getBackendRoles())) {
                throw new IllegalStateException("Backend roles should not be null");
            }
            return user.getBackendRoles() != null
                && new HashSet<>(mlModelGroup.getBackendRoles()).stream().anyMatch(x -> user.getBackendRoles().contains(x));
        }
        throw new IllegalStateException("Access shouldn't be null");
    }

    public boolean isModelAccessControlEnabled() {
        return modelAccessControlEnabled;
    }

    public SearchSourceBuilder addUserBackendRolesFilter(User user, SearchSourceBuilder searchSourceBuilder) {
        BoolQueryBuilder boolQueryBuilder = new BoolQueryBuilder();
        boolQueryBuilder.should(QueryBuilders.termQuery(MLModelGroup.ACCESS, AccessMode.PUBLIC.getValue()));
        boolQueryBuilder.should(QueryBuilders.termsQuery(BACKEND_ROLES_FIELD + ".keyword", user.getBackendRoles()));

        BoolQueryBuilder privateBoolQuery = new BoolQueryBuilder();
        String ownerName = "owner.name.keyword";
        TermQueryBuilder ownerNameTermQuery = QueryBuilders.termQuery(ownerName, user.getName());
        NestedQueryBuilder nestedQueryBuilder = new NestedQueryBuilder(MLModelGroup.OWNER, ownerNameTermQuery, ScoreMode.None);
        privateBoolQuery.must(nestedQueryBuilder);
        privateBoolQuery.must(QueryBuilders.termQuery(MLModelGroup.ACCESS, AccessMode.PRIVATE.getValue()));
        boolQueryBuilder.should(privateBoolQuery);
        QueryBuilder query = searchSourceBuilder.query();
        if (query == null) {
            searchSourceBuilder.query(boolQueryBuilder);
        } else if (query instanceof BoolQueryBuilder) {
            ((BoolQueryBuilder) query).filter(boolQueryBuilder);
        } else {
            BoolQueryBuilder rewriteQuery = new BoolQueryBuilder();
            rewriteQuery.must(query);
            rewriteQuery.filter(boolQueryBuilder);
            searchSourceBuilder.query(rewriteQuery);
        }
        return searchSourceBuilder;
    }

    public SearchSourceBuilder createSearchSourceBuilder(User user) {
        return addUserBackendRolesFilter(user, new SearchSourceBuilder());
    }

    public QueryBuilder mergeWithAccessFilter(QueryBuilder existing, Set<String> ids) {
        QueryBuilder accessFilter = (ids == null || ids.isEmpty())
            ? QueryBuilders.boolQuery().mustNot(QueryBuilders.matchAllQuery()) // deny-all
            : QueryBuilders.idsQuery().addIds(ids.toArray(new String[0])); // use termsQuery(field, ids) if not _id

        if (existing == null)
            return QueryBuilders.boolQuery().filter(accessFilter);
        if (existing instanceof BoolQueryBuilder) {
            ((BoolQueryBuilder) existing).filter(accessFilter);
            return existing;
        }
        return QueryBuilders.boolQuery().must(existing).filter(accessFilter);
    }
}
