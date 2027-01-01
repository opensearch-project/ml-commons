/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.helper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED;
import static org.opensearch.ml.task.MLPredictTaskRunnerTests.USER_STRING;
import static org.opensearch.ml.utils.TestHelper.clusterSetting;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.get.GetResponse;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.commons.ConfigConstants;
import org.opensearch.commons.authuser.User;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesArray;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.get.GetResult;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.MatchAllQueryBuilder;
import org.opensearch.ml.common.AccessMode;
import org.opensearch.ml.common.CommonValue;
import org.opensearch.ml.common.connector.AbstractConnector;
import org.opensearch.ml.common.connector.Connector;
import org.opensearch.ml.common.connector.ConnectorProtocols;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.remote.metadata.client.GetDataObjectRequest;
import org.opensearch.remote.metadata.client.GetDataObjectResponse;
import org.opensearch.remote.metadata.client.SdkClient;
import org.opensearch.remote.metadata.client.impl.SdkClientFactory;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.Client;

import com.google.common.collect.ImmutableList;

public class ConnectorAccessControlHelperTests extends OpenSearchTestCase {

    @Mock
    ClusterService clusterService;

    @Mock
    Client client;

    @Mock
    private ActionListener<Boolean> actionListener;

    @Mock
    private ActionListener<Connector> getConnectorActionListener;

    @Mock
    private ThreadPool threadPool;

    ThreadContext threadContext;

    private ConnectorAccessControlHelper connectorAccessControlHelper;

    private GetResponse getResponse;

    private User user;

    SdkClient sdkClient;

    @Mock
    NamedXContentRegistry xContentRegistry;

    @Mock
    MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        Settings settings = Settings.builder().put(ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED.getKey(), true).build();
        sdkClient = SdkClientFactory.createSdkClient(client, NamedXContentRegistry.EMPTY, Collections.emptyMap());
        threadContext = new ThreadContext(settings);
        ClusterSettings clusterSettings = clusterSetting(settings, ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED);
        when(clusterService.getClusterSettings()).thenReturn(clusterSettings);
        when(mlFeatureEnabledSetting.isMultiTenancyEnabled()).thenReturn(false);
        connectorAccessControlHelper = spy(new ConnectorAccessControlHelper(clusterService, settings));
        user = User.parse("mockUser|role-1,role-2|null");

        getResponse = createGetResponse(null);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
    }

    @Test
    public void test_hasPermission_user_null_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(null, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connectorAccessControl_not_enabled_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        Settings settings = Settings.builder().put(ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED.getKey(), false).build();
        ClusterSettings clusterSettings = clusterSetting(settings, ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED);
        when(clusterService.getClusterSettings()).thenReturn(clusterSettings);
        ConnectorAccessControlHelper connectorAccessControlHelper = new ConnectorAccessControlHelper(clusterService, settings);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connectorOwner_is_null_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getOwner()).thenReturn(null);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connectorOwner_is_null_access_private_return_false() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getOwner()).thenReturn(null);
        when(httpConnector.getAccess()).thenReturn(AccessMode.PRIVATE);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertFalse(hasPermission);
    }

    @Test
    public void test_hasPermission_connectorOwner_is_null_access_restricted_userHasBackendRole_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getOwner()).thenReturn(null);
        when(httpConnector.getAccess()).thenReturn(AccessMode.RESTRICTED);
        when(httpConnector.getBackendRoles()).thenReturn(ImmutableList.of("role-1"));
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connectorOwner_is_null_access_restricted_userNotHasBackendRole_return_false() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getOwner()).thenReturn(null);
        when(httpConnector.getAccess()).thenReturn(AccessMode.RESTRICTED);
        when(httpConnector.getBackendRoles()).thenReturn(ImmutableList.of("role-3"));
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertFalse(hasPermission);
    }

    @Test
    public void test_hasPermission_user_is_admin_return_true() {
        User user = User.parse("admin|role-1|all_access");
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, mock(HttpConnector.class));
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connector_isPublic_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getAccess()).thenReturn(AccessMode.PUBLIC);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connector_isPrivate_userIsOwner_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getAccess()).thenReturn(AccessMode.PRIVATE);
        when(httpConnector.getOwner()).thenReturn(user);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connector_isPrivate_userIsNotOwner_return_false() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getAccess()).thenReturn(AccessMode.PRIVATE);
        User user1 = User.parse(USER_STRING);
        when(httpConnector.getOwner()).thenReturn(user);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user1, httpConnector);
        assertFalse(hasPermission);
    }

    @Test
    public void test_hasPermission_connector_isRestricted_userHasBackendRole_return_true() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getAccess()).thenReturn(AccessMode.RESTRICTED);
        when(httpConnector.getBackendRoles()).thenReturn(ImmutableList.of("role-1"));
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertTrue(hasPermission);
    }

    @Test
    public void test_hasPermission_connector_isRestricted_userNotHasBackendRole_return_false() {
        HttpConnector httpConnector = mock(HttpConnector.class);
        when(httpConnector.getAccess()).thenReturn(AccessMode.RESTRICTED);
        when(httpConnector.getBackendRoles()).thenReturn(ImmutableList.of("role-3"));
        when(httpConnector.getOwner()).thenReturn(user);
        boolean hasPermission = connectorAccessControlHelper.hasPermission(user, httpConnector);
        assertFalse(hasPermission);
    }

    // todo: will remove this later
    public void test_validateConnectorAccess_user_isAdmin_return_true_old() {
        String userString = "admin|role-1|all_access";
        Settings settings = Settings.builder().put(ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED.getKey(), true).build();
        ThreadContext threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, userString);

        connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        verify(actionListener).onResponse(true);
    }

    @Test
    public void test_validateConnectorAccess_user_isAdmin_return_true() {
        String userString = "admin|role-1|all_access";
        Settings settings = Settings.builder().put(ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED.getKey(), true).build();
        ThreadContext threadContext = new ThreadContext(settings);
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, userString);

        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);
        verify(actionListener).onResponse(true);
    }

    // todo will remove later.
    @Test
    public void test_validateConnectorAccess_explicitUser_isCheckedInsteadOfTheThreadContext() {
        // No user in the thread context, as inside a stashed context; the caller passes the user it captured before.
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        HttpConnector httpConnector = HttpConnector
            .builder()
            .name("testConnector")
            .protocol(ConnectorProtocols.HTTP)
            .owner(User.parse("owner|role-3|null"))
            .description("This is test connector")
            .backendRoles(Collections.singletonList("role-3"))
            .accessMode(AccessMode.RESTRICTED)
            .build();
        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(5);
            listener.onResponse(httpConnector);
            return null;
        }).when(connectorAccessControlHelper).getConnector(any(), any(), any(), any(), any(), any());

        connectorAccessControlHelper
            .validateConnectorAccess(sdkClient, client, user, "anyId", null, mlFeatureEnabledSetting, actionListener);

        verify(actionListener).onResponse(false);
    }

    @Test
    public void test_validateConnectorAccess_noUserInThreadContext_isTakenForAccessControlDisabled() {
        // The overload without a user reads the thread context; an empty one means a cluster without the security
        // plugin, so it grants. Callers inside a stashed context must use the overload that takes the user.
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);

        verify(actionListener).onResponse(true);
        verify(connectorAccessControlHelper, never()).getConnector(any(), any(), any(), any(), any(), any());
    }

    @Test
    public void test_validateConnectorAccess_explicitAdminUser_return_true() {
        User admin = User.parse("admin|role-1|all_access");

        connectorAccessControlHelper
            .validateConnectorAccess(sdkClient, client, admin, "anyId", null, mlFeatureEnabledSetting, actionListener);

        verify(actionListener).onResponse(true);
        verify(connectorAccessControlHelper, never()).getConnector(any(), any(), any(), any(), any(), any());
    }

    public void test_validateConnectorAccess_user_isNotAdmin_hasNoBackendRole_return_false_old() {
        GetResponse getResponse = createGetResponse(ImmutableList.of("role-3"));
        Client client = mock(Client.class);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);

        connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        verify(actionListener).onResponse(false);
    }

    @Test
    public void test_validateConnectorAccess_user_isNotAdmin_hasNoBackendRole_return_false() throws Exception {
        // Mock the client thread pool
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        // Set up user context
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);
        // Create HttpConnector
        HttpConnector httpConnector = HttpConnector.builder()
                .name("testConnector")
                .protocol(ConnectorProtocols.HTTP)
                .owner(user)
                .description("This is test connector")
                .backendRoles(Collections.singletonList("role-3"))
                .accessMode(AccessMode.RESTRICTED)
                .build();

        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(5);
            listener.onResponse(httpConnector);
            return null;
        }).when(connectorAccessControlHelper).getConnector(any(), any(), any(), any(), any(), any());

        // Execute the validation
        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);

        // Verify the action listener was called with false
        verify(actionListener).onResponse(false);
    }

    @Test
    public void test_validateConnectorAccess_user_isNotAdmin_hasBackendRole_return_true() {
        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);
        verify(actionListener).onResponse(true);
    }

    // todo will remove later
    public void test_validateConnectorAccess_user_isNotAdmin_hasBackendRole_return_true_old() {
        connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        verify(actionListener).onResponse(true);
    }

    @Test
    public void test_validateConnectorAccess_connectorNotFound_return_false() {
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(5);
            listener.onFailure(new OpenSearchStatusException("Failed to find connector", RestStatus.NOT_FOUND));
            return null;
        }).when(connectorAccessControlHelper).getConnector(any(), any(), any(), any(), any(), any());
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);

        // connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);
        verify(actionListener, times(1)).onFailure(any(OpenSearchStatusException.class));
    }

    // todo will remove later
    public void test_validateConnectorAccess_connectorNotFound_return_false_old() {
        Client client = mock(Client.class);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(null);
            return null;
        }).when(client).get(any(), any());
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);

        connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        verify(actionListener, times(1)).onFailure(any(OpenSearchStatusException.class));
    }

    @Test
    public void test_validateConnectorAccess_searchConnectorException_return_false() {
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(5);
            listener.onFailure(new RuntimeException("Failed to find connector"));
            return null;
        }).when(connectorAccessControlHelper).getConnector(any(), any(), any(), any(), any(), any());
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);

        // connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);
        verify(actionListener, times(1)).onFailure(any(RuntimeException.class));
    }

    @Test
    public void test_validateConnectorAccess_old_getConnectorThrows_return_failure() {
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);
        doAnswer(invocation -> { throw new RuntimeException("get connector failed"); })
            .when(connectorAccessControlHelper)
            .getConnector(any(Client.class), anyString(), any());

        connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof RuntimeException);
        assertEquals("get connector failed", exceptionCaptor.getValue().getMessage());
    }

    @Test
    public void test_validateConnectorAccess_sdk_getConnectorThrows_return_failure() {
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);
        doAnswer(invocation -> { throw new RuntimeException("get connector failed"); })
            .when(connectorAccessControlHelper)
            .getConnector(any(), any(), any(), any(), any(), any());

        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", null, mlFeatureEnabledSetting, actionListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(actionListener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof RuntimeException);
        assertEquals("get connector failed", exceptionCaptor.getValue().getMessage());
    }

    // todo will remove later
    public void test_validateConnectorAccess_searchConnectorException_return_false_old() {
        Client client = mock(Client.class);
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("runtime exception"));
            return null;
        }).when(client).get(any(), any());
        when(client.threadPool()).thenReturn(threadPool);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);

        connectorAccessControlHelper.validateConnectorAccess(client, "anyId", actionListener);
        verify(actionListener).onFailure(any(OpenSearchStatusException.class));
    }

    @Test
    public void test_skipConnectorAccessControl_userIsNull_return_true() {
        boolean skip = connectorAccessControlHelper.skipConnectorAccessControl(null);
        assertTrue(skip);
    }

    @Test
    public void test_skipConnectorAccessControl_connectorAccessControl_notEnabled_return_true() {
        Settings settings = Settings.builder().put(ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED.getKey(), false).build();
        ClusterSettings clusterSettings = clusterSetting(settings, ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED);
        when(clusterService.getClusterSettings()).thenReturn(clusterSettings);
        ConnectorAccessControlHelper connectorAccessControlHelper = new ConnectorAccessControlHelper(clusterService, settings);
        boolean skip = connectorAccessControlHelper.skipConnectorAccessControl(user);
        assertTrue(skip);
    }

    @Test
    public void test_skipConnectorAccessControl_userIsAdmin_return_true() {
        User user = User.parse("admin|role-1|all_access");
        boolean skip = connectorAccessControlHelper.skipConnectorAccessControl(user);
        assertTrue(skip);
    }

    @Test
    public void test_accessControlNotEnabled_connectorAccessControl_notEnabled_return_true() {
        Settings settings = Settings.builder().put(ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED.getKey(), false).build();
        ClusterSettings clusterSettings = clusterSetting(settings, ML_COMMONS_CONNECTOR_ACCESS_CONTROL_ENABLED);
        when(clusterService.getClusterSettings()).thenReturn(clusterSettings);
        ConnectorAccessControlHelper connectorAccessControlHelper = new ConnectorAccessControlHelper(clusterService, settings);
        boolean skip = connectorAccessControlHelper.accessControlNotEnabled(user);
        assertTrue(skip);
    }

    @Test
    public void test_accessControlNotEnabled_userIsNull_return_true() {
        boolean notEnabled = connectorAccessControlHelper.accessControlNotEnabled(null);
        assertTrue(notEnabled);
    }

    @Test
    public void test_validateConnectorAccess_multiTenancyEnabled_adminDoesNotBypassConnectorFetch() {
        when(mlFeatureEnabledSetting.isMultiTenancyEnabled()).thenReturn(true);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, "admin|role-1|all_access");
        HttpConnector httpConnector = createRestrictedConnectorWithTenant("tenant-a", ImmutableList.of("role-3"));
        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(5);
            listener.onResponse(httpConnector);
            return null;
        }).when(connectorAccessControlHelper).getConnector(any(), any(), any(), any(), any(), any());

        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", "tenant-a", mlFeatureEnabledSetting, actionListener);

        verify(connectorAccessControlHelper, times(1)).getConnector(any(), any(), any(), any(), any(), any());
        verify(actionListener).onResponse(true);
    }

    @Test
    public void test_validateConnectorAccess_multiTenancyEnabled_tenantMismatch_returnsForbiddenOnce() {
        when(mlFeatureEnabledSetting.isMultiTenancyEnabled()).thenReturn(true);
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);
        HttpConnector httpConnector = createRestrictedConnectorWithTenant("tenant-b", ImmutableList.of("role-1"));
        doAnswer(invocation -> {
            ActionListener<Connector> listener = invocation.getArgument(5);
            listener.onResponse(httpConnector);
            return null;
        }).when(connectorAccessControlHelper).getConnector(any(), any(), any(), any(), any(), any());

        connectorAccessControlHelper.validateConnectorAccess(sdkClient, client, "anyId", "tenant-a", mlFeatureEnabledSetting, actionListener);

        verify(actionListener, times(1)).onFailure(any(OpenSearchStatusException.class));
        verify(actionListener, never()).onResponse(anyBoolean());
    }

    @Test
    public void test_validateConnectorAccess_syncRestrictedConnector_userWithoutRole_returnsFalse() {
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, USER_STRING);
        HttpConnector httpConnector = createRestrictedConnectorWithTenant(null, ImmutableList.of("role-3"));

        boolean hasAccess = connectorAccessControlHelper.validateConnectorAccess(client, httpConnector);

        assertFalse(hasAccess);
    }

    @Test
    public void test_validateConnectorAccess_syncRestrictedConnector_admin_returnsTrue() {
        threadContext.putTransient(ConfigConstants.OPENSEARCH_SECURITY_USER_INFO_THREAD_CONTEXT, "admin|role-1|all_access");
        HttpConnector httpConnector = createRestrictedConnectorWithTenant(null, ImmutableList.of("role-3"));

        boolean hasAccess = connectorAccessControlHelper.validateConnectorAccess(client, httpConnector);

        assertTrue(hasAccess);
    }

    @Test
    public void test_addUserBackendRolesFilter_nullQuery() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        SearchSourceBuilder result = connectorAccessControlHelper.addUserBackendRolesFilter(user, searchSourceBuilder);
        assertNotNull(result);
    }

    @Test
    public void test_addUserBackendRolesFilter_boolQuery() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        searchSourceBuilder.query(new BoolQueryBuilder());
        SearchSourceBuilder result = connectorAccessControlHelper.addUserBackendRolesFilter(user, searchSourceBuilder);
        assertEquals("bool", result.query().getName());
    }

    @Test
    public void test_addUserBackendRolesFilter_nonBoolQuery() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        searchSourceBuilder.query(new MatchAllQueryBuilder());
        SearchSourceBuilder result = connectorAccessControlHelper.addUserBackendRolesFilter(user, searchSourceBuilder);
        assertEquals("bool", result.query().getName());
    }

    @Test
    public void test_addUserBackendRolesFilter_nullQuery_hasExpectedShouldClauses() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        SearchSourceBuilder result = connectorAccessControlHelper.addUserBackendRolesFilter(user, searchSourceBuilder);

        String queryString = result.query().toString();
        assertTrue(queryString.contains("public"));
        assertTrue(queryString.contains("backend_roles.keyword"));
        assertTrue(queryString.contains("owner.name.keyword"));
        assertTrue(queryString.contains("private"));
    }

    @Test
    public void test_addUserBackendRolesFilter_existingBoolQuery_addsFilterClause() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        searchSourceBuilder.query(new BoolQueryBuilder().must(new MatchAllQueryBuilder()));
        SearchSourceBuilder result = connectorAccessControlHelper.addUserBackendRolesFilter(user, searchSourceBuilder);

        BoolQueryBuilder query = (BoolQueryBuilder) result.query();
        assertEquals(1, query.must().size());
        assertEquals(1, query.filter().size());
    }

    @Test
    public void test_addUserBackendRolesFilter_nonBoolQuery_rewritesWithMustAndFilter() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
        searchSourceBuilder.query(new MatchAllQueryBuilder());
        SearchSourceBuilder result = connectorAccessControlHelper.addUserBackendRolesFilter(user, searchSourceBuilder);

        BoolQueryBuilder query = (BoolQueryBuilder) result.query();
        assertEquals(1, query.must().size());
        assertEquals(1, query.filter().size());
    }

    @Test
    public void testGetConnectorHappyCase() throws IOException, InterruptedException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        GetResponse getResponse = prepareConnector();

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener
            );
        ArgumentCaptor<Connector> argumentCaptor = ArgumentCaptor.forClass(Connector.class);
        verify(getConnectorActionListener).onResponse(argumentCaptor.capture());

        // Verify the captured connector
        Connector capturedConnector = argumentCaptor.getValue();
        assertNotNull(capturedConnector);
        assertEquals("test_connector", capturedConnector.getName());
    }

    @Test
    public void testGetConnectorHappyCase_removesCredentialFromResponse() throws IOException, InterruptedException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        GetResponse getResponse = prepareConnectorWithCredential();

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<Connector> argumentCaptor = ArgumentCaptor.forClass(Connector.class);
        verify(getConnectorActionListener).onResponse(argumentCaptor.capture());
        assertNull(((AbstractConnector) argumentCaptor.getValue()).getCredential());
    }

    @Test
    public void testGetConnectorException() throws IOException, InterruptedException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Failed to get connector"));
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<Exception> argumentCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(getConnectorActionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to get data object from index .plugins-ml-connector", argumentCaptor.getValue().getMessage());
    }

    @Test
    public void testGetConnectorIndexNotFound() throws IOException, InterruptedException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();

        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onFailure(new IndexNotFoundException("Index not found"));
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(getConnectorActionListener).onFailure(argumentCaptor.capture());
        assertEquals("Failed to find connector", argumentCaptor.getValue().getMessage());
        assertEquals(RestStatus.NOT_FOUND, argumentCaptor.getValue().status());
    }

    @Test
    public void testGetConnectorOldParseExceptionForMalformedPayload() {
        GetResponse malformedResponse = createMalformedGetResponse();
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(malformedResponse);
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper.getConnector(client, "connectorId", getConnectorActionListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(getConnectorActionListener).onFailure(exceptionCaptor.capture());
        assertNotNull(exceptionCaptor.getValue().getMessage());
        verify(getConnectorActionListener, never()).onResponse(any());
    }

    @Test
    public void testGetConnectorNotFoundWhenResponseIsNull() throws IOException, InterruptedException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(null);
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<OpenSearchStatusException> argumentCaptor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(getConnectorActionListener).onFailure(argumentCaptor.capture());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, argumentCaptor.getValue().status());
    }

    @Test
    public void testGetConnectorSdkNotFoundWhenResponseDoesNotExist() {
        SdkClient mockSdkClient = mock(SdkClient.class);
        GetDataObjectResponse response = mock(GetDataObjectResponse.class);
        GetResponse getResponse = new GetResponse(new GetResult("indexName", "111", -2, 0, 1, false, null, null, null));
        when(response.getResponse()).thenReturn(getResponse);
        CompletionStage<GetDataObjectResponse> future = CompletableFuture.completedStage(response);
        when(mockSdkClient.getDataObjectAsync(any(GetDataObjectRequest.class))).thenReturn(future);

        GetDataObjectRequest request = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        connectorAccessControlHelper
            .getConnector(
                mockSdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                request,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<OpenSearchStatusException> captor = ArgumentCaptor.forClass(OpenSearchStatusException.class);
        verify(getConnectorActionListener).onFailure(captor.capture());
        assertEquals(RestStatus.NOT_FOUND, captor.getValue().status());
    }

    @Test
    public void testGetConnectorParseExceptionForMalformedConnectorPayload() throws IOException, InterruptedException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        GetResponse malformedResponse = createMalformedGetResponse();
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(malformedResponse);
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(getConnectorActionListener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof OpenSearchStatusException);
        OpenSearchStatusException exception = (OpenSearchStatusException) exceptionCaptor.getValue();
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, exception.status());
        assertTrue(exception.getMessage().contains("Failed to get data object from index"));
        verify(getConnectorActionListener, never()).onResponse(any());
    }

    @Test
    public void testGetConnectorSdkParseExceptionForMalformedPayload() {
        SdkClient mockSdkClient = mock(SdkClient.class);
        GetDataObjectResponse response = mock(GetDataObjectResponse.class);
        when(response.getResponse()).thenReturn(createMalformedGetResponse());
        CompletionStage<GetDataObjectResponse> future = CompletableFuture.completedStage(response);
        when(mockSdkClient.getDataObjectAsync(any(GetDataObjectRequest.class))).thenReturn(future);

        GetDataObjectRequest request = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        connectorAccessControlHelper
            .getConnector(
                mockSdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                request,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(getConnectorActionListener).onFailure(exceptionCaptor.capture());
        assertNotNull(exceptionCaptor.getValue().getMessage());
        assertFalse(exceptionCaptor.getValue() instanceof OpenSearchStatusException);
        verify(getConnectorActionListener, never()).onResponse(any());
    }

    @Test
    public void testGetConnectorSdkOuterCatchWhenResponseAccessThrows() {
        SdkClient mockSdkClient = mock(SdkClient.class);
        GetDataObjectResponse response = mock(GetDataObjectResponse.class);
        when(response.getResponse()).thenThrow(new RuntimeException("response access failure"));
        CompletionStage<GetDataObjectResponse> future = CompletableFuture.completedStage(response);
        when(mockSdkClient.getDataObjectAsync(any(GetDataObjectRequest.class))).thenReturn(future);

        GetDataObjectRequest request = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        connectorAccessControlHelper
            .getConnector(
                mockSdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                request,
                "connectorId",
                getConnectorActionListener
            );

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(getConnectorActionListener).onFailure(captor.capture());
        assertEquals("response access failure", captor.getValue().getMessage());
    }

    @Test
    public void test_skipConnectorAccessControl_normalUserAndAccessEnabled_return_false() {
        User normalUser = User.parse(USER_STRING);

        boolean skip = connectorAccessControlHelper.skipConnectorAccessControl(normalUser);

        assertFalse(skip);
    }

    @Test
    public void test_accessControlNotEnabled_normalUserAndAccessEnabled_return_false() {
        User normalUser = User.parse(USER_STRING);
        assertFalse(connectorAccessControlHelper.accessControlNotEnabled(normalUser));
    }

    @Test
    public void test_isAdmin_nullUser_returnsFalse() {
        assertFalse(ConnectorAccessControlHelper.isAdmin(null));
    }

    @Test
    public void test_isAdmin_emptyRoles_returnsFalse() {
        User emptyRolesUser = User.parse("userA|role-1|");
        assertFalse(ConnectorAccessControlHelper.isAdmin(emptyRolesUser));
    }

    @Test
    public void test_isAdmin_nonAdminRole_returnsFalse() {
        User nonAdmin = User.parse(USER_STRING);
        assertFalse(ConnectorAccessControlHelper.isAdmin(nonAdmin));
    }

    @Test
    public void test_isAdmin_allAccessRole_returnsTrue() {
        User admin = User.parse("admin|role-1|all_access");
        assertTrue(ConnectorAccessControlHelper.isAdmin(admin));
    }

    @Test
    public void testGetConnector_keepingTheCredential_returnsItIntact() throws IOException {
        GetDataObjectRequest getRequest = GetDataObjectRequest.builder().index(CommonValue.ML_CONNECTOR_INDEX).id("connectorId").build();
        GetResponse getResponse = prepareConnectorWithCredential();
        doAnswer(invocation -> {
            ActionListener<GetResponse> listener = invocation.getArgument(1);
            listener.onResponse(getResponse);
            return null;
        }).when(client).get(any(), any());

        connectorAccessControlHelper
            .getConnector(
                sdkClient,
                client,
                client.threadPool().getThreadContext().newStoredContext(true),
                getRequest,
                "connectorId",
                getConnectorActionListener,
                true
            );

        ArgumentCaptor<Connector> argumentCaptor = ArgumentCaptor.forClass(Connector.class);
        verify(getConnectorActionListener).onResponse(argumentCaptor.capture());
        assertEquals(Map.of("api_key", "secret"), argumentCaptor.getValue().getCredential());
    }

    private GetResponse createGetResponse(List<String> backendRoles) {
        HttpConnector httpConnector = HttpConnector
            .builder()
            .name("testConnector")
            .protocol(ConnectorProtocols.HTTP)
            .owner(user)
            .description("This is test connector")
            .backendRoles(Optional.ofNullable(backendRoles).orElse(ImmutableList.of("role-1")))
            .accessMode(AccessMode.RESTRICTED)
            .build();
        XContentBuilder content;
        try {
            content = httpConnector.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult(CommonValue.ML_MODEL_GROUP_INDEX, "111", 111l, 111l, 111l, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }

    public GetResponse prepareConnector() throws IOException {
        HttpConnector httpConnector = HttpConnector.builder().name("test_connector").protocol("http").build();
        XContentBuilder content = httpConnector.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult("indexName", "111", 111l, 111l, 111l, true, bytesReference, null, null);
        GetResponse getResponse = new GetResponse(getResult);
        return getResponse;
    }

    public GetResponse prepareConnectorWithCredential() throws IOException {
        Map<String, String> credential = new HashMap<>();
        credential.put("api_key", "secret");
        HttpConnector httpConnector = HttpConnector.builder().name("test_connector").protocol("http").credential(credential).build();
        XContentBuilder content = httpConnector.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);
        BytesReference bytesReference = BytesReference.bytes(content);
        GetResult getResult = new GetResult("indexName", "111", 111l, 111l, 111l, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }

    private GetResponse createMalformedGetResponse() {
        BytesReference bytesReference = new BytesArray("[]");
        GetResult getResult = new GetResult("indexName", "111", 111l, 111l, 111l, true, bytesReference, null, null);
        return new GetResponse(getResult);
    }

    private HttpConnector createRestrictedConnectorWithTenant(String tenantId, List<String> backendRoles) {
        return HttpConnector
            .builder()
            .name("testConnector")
            .protocol(ConnectorProtocols.HTTP)
            .owner(User.parse(USER_STRING))
            .description("This is test connector")
            .backendRoles(backendRoles)
            .tenantId(tenantId)
            .accessMode(AccessMode.RESTRICTED)
            .build();
    }
}
