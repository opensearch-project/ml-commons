/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import static org.opensearch.commons.ConfigConstants.OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_FILEPATH;
import static org.opensearch.ml.rest.SecureMLRestIT.generatePassword;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.opensearch.client.Request;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.client.RestClient;
import org.opensearch.common.io.PathUtils;
import org.opensearch.common.settings.Settings;
import org.opensearch.commons.rest.SecureRestClientBuilder;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.model.BaseModelConfig.FrameworkType;
import org.opensearch.ml.common.model.MLModelFormat;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.common.model.TextEmbeddingModelConfig;
import org.opensearch.ml.common.transport.model_group.MLRegisterModelGroupInput;
import org.opensearch.ml.common.transport.upload_chunk.MLRegisterModelMetaInput;
import org.opensearch.ml.common.transport.upload_chunk.MLUploadModelChunkInput;
import org.opensearch.ml.utils.TestHelper;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * End-to-end coverage for models as a resource-sharing resource type.
 * <p>
 * Only meaningful with the security plugin installed, resource sharing enabled, and {@code ml-model} listed in
 * {@code plugins.security.resource_sharing.protected_types} - which is what the integTest cluster sets when run with
 * {@code -Dhttps=true -Dresource_sharing.enabled=true}. Drop {@code ml-model} from that list and the denial assertions
 * below stop failing for the right reason; that is the negative control for this suite.
 * <p>
 * Everything is asserted through the public API. {@code .plugins-ml-model} and the sharing indices are protected
 * system indices, so an ordinary admin REST client is answered as though their documents do not exist - inspecting
 * them from a test proves nothing. Access decisions and the security resource-list API are observable, so they are
 * what this suite checks.
 */
public class MLModelResourceSharingRestIT extends MLCommonsRestTestCase {

    private static final String SHARE_ENDPOINT = "_plugins/_security/api/resource/share";
    private static final String RESOURCE_LIST_ENDPOINT = "_plugins/_security/api/resource/list";
    private static final String MODEL_RESOURCE_TYPE = "ml-model";
    private static final String GROUP_RESOURCE_TYPE = "ml-model-group";
    private static final String READ_ONLY = "ml_read_only";
    private static final String READ_WRITE = "ml_read_write";
    private static final String FULL_ACCESS = "ml_full_access";
    private static final String OPENAI_URL = "https://api.openai.com/v1/chat/completions";
    // Port 9 on loopback accepts no connections, so a predict that passes authorization fails on the call instead.
    private static final String UNREACHABLE_URL = "https://127.0.0.1:9/v1/chat/completions";
    // The connector checks its URL when it runs, after the predict is authorized
    private static final String ENDPOINT_FAILURE = "Connector URL is not matching the trusted connector endpoint regex";

    private final String owner = "rs_model_owner";
    private final String other = "rs_model_other";
    private RestClient ownerClient;
    private RestClient otherClient;
    private boolean ownerCreated;
    private boolean otherCreated;
    private String lastModelGroupId;

    /**
     * On a security-enabled cluster the node starts accepting connections before the security plugin has initialized
     * its configuration index - the node log carries "OpenSearch Security not initialized" during that window, and a
     * request that lands in it fails with "Unrecognized SSL message, plaintext connection?", taking the test with it.
     * The framework issues the first request from a {@code @Before}, and JUnit rejects overriding that method, so the
     * only place to wait is a {@code @BeforeClass} - it runs ahead of every {@code @Before}, including the base
     * class's.
     * <p>
     * {@code GET _nodes/plugins} is not a sufficient signal - it answers before security is initialized. The security
     * plugin's own health endpoint is, and it needs no credentials. This throws if security never comes up, so it
     * cannot pass silently.
     */
    @BeforeClass
    public static void waitForSecurityInitialization() throws Exception {
        String cluster = System.getProperty("tests.rest.cluster");
        boolean https = Optional.ofNullable(System.getProperty("https")).map("true"::equalsIgnoreCase).orElse(false);
        if (!https || cluster == null || cluster.isBlank()) {
            return;
        }

        String[] urls = cluster.split(",");
        HttpHost[] hosts = new HttpHost[urls.length];
        for (int i = 0; i < urls.length; i++) {
            String url = urls[i].trim();
            int separator = url.lastIndexOf(':');
            hosts[i] = new HttpHost("https", url.substring(0, separator), Integer.parseInt(url.substring(separator + 1)));
        }
        String user = Optional.ofNullable(System.getProperty("user")).orElse("admin");
        String password = Optional.ofNullable(System.getProperty("password")).orElse("admin");

        Exception last = null;
        for (int attempt = 0; attempt < 60; attempt++) {
            try (RestClient probe = new SecureRestClientBuilder(hosts, true, user, password).setSocketTimeout(10000).build()) {
                Response response = probe.performRequest(new Request("GET", "_plugins/_security/health"));
                String body = EntityUtils.toString(response.getEntity());
                if (body.contains("\"status\":\"UP\"")) {
                    return;
                }
                last = new IllegalStateException("security health reported: " + body);
            } catch (Exception e) {
                last = e;
            }
            Thread.sleep(1000);
        }
        throw new AssertionError("the security plugin never reported UP; secure tests cannot run", last);
    }

    /**
     * The shared {@code buildClient} builds the super-admin client with {@code SecureRestClientBuilder(settings, path)},
     * which derives its endpoint from settings - {@code http.port: 9200} on localhost - instead of from the cluster's
     * host list. The gradle test cluster binds a random port on IPv6 loopback, so that client reaches either whatever
     * occupies 9200 (a plaintext dev cluster produces "Unrecognized SSL message, plaintext connection?") or nothing at
     * all. Every test then dies before its first assertion.
     * <p>
     * Certificate authentication has to stay, because cleanup deletes system indices such as
     * {@code .plugins-ml-model-group} and only the kirk super-admin certificate may do that - basic-auth admin gets a
     * 403. The three-argument constructor keeps the certificate and takes the real hosts, which is the whole fix.
     */
    @Override
    protected RestClient buildClient(Settings settings, HttpHost[] hosts) throws IOException {
        if (isHttps() && settings.get(OPENSEARCH_SECURITY_SSL_HTTP_KEYSTORE_FILEPATH) != null) {
            try {
                URI uri = getClass().getClassLoader().getResource("security/sample.pem").toURI();
                Path configPath = PathUtils.get(uri).getParent().toAbsolutePath();
                return new SecureRestClientBuilder(settings, configPath, hosts).build();
            } catch (URISyntaxException e) {
                throw new IOException("could not resolve the test certificate directory", e);
            }
        }
        return super.buildClient(settings, hosts);
    }

    @Before
    public void setupUsers() throws IOException {
        if (!isHttps()) {
            throw new IllegalArgumentException("Resource-sharing tests require HTTPS; run with -Dhttps=true");
        }
        assumeTypeIsProtected(MODEL_RESOURCE_TYPE);

        String ownerPw = generatePassword(owner);
        createUser(owner, ownerPw, ImmutableList.of());
        ownerCreated = true;
        ownerClient = new SecureRestClientBuilder(getClusterHosts().toArray(new HttpHost[0]), isHttps(), owner, ownerPw)
            .setSocketTimeout(60000)
            .build();

        String otherPw = generatePassword(other);
        createUser(other, otherPw, ImmutableList.of());
        otherCreated = true;
        otherClient = new SecureRestClientBuilder(getClusterHosts().toArray(new HttpHost[0]), isHttps(), other, otherPw)
            .setSocketTimeout(60000)
            .build();

        // Both users hold every ML action permission, so any denial below comes from resource sharing rather than from
        // a missing cluster permission. That is the whole point of the suite.
        createRoleMapping("ml_full_access", ImmutableList.of(owner, other));
    }

    @After
    public void cleanupUsers() throws IOException {
        // Null-safe so that a failure in setup surfaces its own cause rather than an NPE from cleanup on top of it
        if (ownerClient != null) {
            ownerClient.close();
        }
        if (otherClient != null) {
            otherClient.close();
        }
        // Only users this run created: when the suite skips because the type is not protected, setup returns before
        // creating them, and deleting a user that does not exist fails the whole class on top of the skip.
        if (ownerCreated) {
            deleteUser(owner);
        }
        if (otherCreated) {
            deleteUser(other);
        }
    }

    public void testUnsharedModelIsDeniedAndSharingGrantsReadOnly() throws IOException {
        String modelId = registerModelAs(ownerClient);

        // Not shared: denied even though this user holds ml_full_access
        assertForbidden(() -> getModel(otherClient, modelId));

        shareModel(modelId, READ_ONLY, other);

        // Shared read-only: get is allowed, update is not
        assertEquals(RestStatus.OK, TestHelper.restStatus(getModel(otherClient, modelId)));
        assertForbidden(() -> updateModel(otherClient, modelId, "renamed_by_other"));

        // The owner keeps write access
        assertEquals(RestStatus.OK, TestHelper.restStatus(updateModel(ownerClient, modelId, "renamed_by_owner")));
    }

    public void testSearchVisibilityMatchesPointCheck() throws IOException {
        String modelId = registerModelAs(ownerClient);

        // A model the caller cannot get must not appear in their search results either. This is the assertion that
        // catches the point check and the search filter disagreeing.
        String beforeShare = searchModels(otherClient);
        assertFalse(
            "an unshared model must not appear in another user's search results, but the response contained it: " + beforeShare,
            beforeShare.contains(modelId)
        );
        assertForbidden(() -> getModel(otherClient, modelId));

        shareModel(modelId, READ_ONLY, other);

        String afterShare = searchModels(otherClient);
        assertTrue("a shared model must appear in search results, but the response was: " + afterShare, afterShare.contains(modelId));
        assertEquals(RestStatus.OK, TestHelper.restStatus(getModel(otherClient, modelId)));
    }

    /** A model's own record is its only authority, so a share of its group grants nothing on the model. */
    public void testAGroupShareGrantsNothingOnItsModels() throws IOException {
        String modelId = registerModelAs(ownerClient);
        String groupId = lastModelGroupId;

        shareResource(groupId, GROUP_RESOURCE_TYPE, FULL_ACCESS, other);

        assertForbidden(() -> getModel(otherClient, modelId));
        assertFalse(searchModels(otherClient).contains(modelId));
        assertForbidden(() -> updateModel(otherClient, modelId, "renamed_via_group_share"));
    }

    public void testModelChunksAreNotShareableResources() throws IOException {
        String modelId = registerModelAs(ownerClient);
        uploadChunk(ownerClient, modelId, 0);
        uploadChunk(ownerClient, modelId, 1);

        // A sharing record exists for the model and for neither of its chunks. Chunks share the model index but carry
        // no resource_type, so they resolve to no provider and are skipped by the index listener.
        //
        // Asserted on the sharing index rather than through GET _plugins/_security/api/resource/list because absence is
        // the point here: the list API reports what a caller can reach, so it cannot show that a chunk has no record of
        // its own. Reading the index needs the super-admin certificate, which is why this is not a public-API check.
        assertTrue("the model must have a sharing record", hasSharingRecord(modelId));
        assertFalse("chunk 0 must not have a sharing record", hasSharingRecord(modelId + "_0"));
        assertFalse("chunk 1 must not have a sharing record", hasSharingRecord(modelId + "_1"));
    }

    /**
     * A model written before {@code resource_type} existed has no record and returns 403 once the type is protected.
     * The migrate API finds it because it has no {@code chunk_number}, also when it has no {@code model_state}, as a
     * model trained before 2.4 has none, so no backfill of {@code resource_type} is needed.
     */
    public void testMigrateFindsAModelWrittenBeforeResourceType() throws IOException {
        String modelId = registerModelAs(ownerClient);
        // Gson keeps each number as written, so the rewritten document differs only by the removed fields
        JsonObject source = JsonParser
            .parseString(
                TestHelper
                    .httpEntityToString(
                        adminClient().performRequest(new Request("GET", "/.plugins-ml-model/_source/" + modelId)).getEntity()
                    )
            )
            .getAsJsonObject();
        source.remove("resource_type");
        source.remove("all_shared_principals");
        source.remove("model_state");
        Request rewrite = new Request("PUT", "/.plugins-ml-model/_doc/" + modelId + "?refresh=true");
        rewrite.setJsonEntity(source.toString());
        adminClient().performRequest(rewrite);
        adminClient().performRequest(new Request("DELETE", "/.plugins-ml-model-sharing/_doc/" + modelId + "?refresh=true"));
        assertForbidden(() -> getModel(ownerClient, modelId));

        Request migrate = new Request("POST", "/_plugins/_security/api/resources/migrate");
        migrate
            .setJsonEntity(
                "{\"source_index\": \".plugins-ml-model\", \"username_path\": \"/user/name\","
                    + " \"backend_roles_path\": \"/user/backend_roles\", \"default_owner\": \""
                    + owner
                    + "\","
                    + " \"default_access_level\": {\"ml-model\": \"ml_read_only\"}}"
            );
        Map<String, Object> response = parseResponse(adminClient().performRequest(migrate));

        assertFalse("the model must not be skipped: " + response, ((List<?>) response.get("skippedResources")).contains(modelId));
        assertTrue("the model must have a sharing record", hasSharingRecord(modelId));
        assertEquals(RestStatus.OK, TestHelper.restStatus(getModel(ownerClient, modelId)));
    }

    /** A move needs read-write access to the target group and keeps the model's own shares. */
    public void testMovingAModelNeedsReadWriteOnTheTargetGroupAndKeepsItsShares() throws IOException {
        String modelId = registerModelAs(ownerClient);
        shareModel(modelId, READ_ONLY, other);
        registerModelAs(otherClient);
        String targetGroupId = lastModelGroupId;
        String move = "{\"model_group_id\":\"" + targetGroupId + "\"}";

        assertForbidden(() -> TestHelper.makeRequest(ownerClient, "PUT", "_plugins/_ml/models/" + modelId, null, move, null));
        assertEquals(RestStatus.OK, TestHelper.restStatus(share(otherClient, targetGroupId, GROUP_RESOURCE_TYPE, READ_WRITE, owner)));
        assertEquals(
            RestStatus.OK,
            TestHelper.restStatus(TestHelper.makeRequest(ownerClient, "PUT", "_plugins/_ml/models/" + modelId, null, move, null))
        );

        assertEquals(RestStatus.OK, TestHelper.restStatus(getModel(otherClient, modelId)));
        assertForbidden(() -> updateModel(otherClient, modelId, "renamed_by_other"));
    }

    /** Registering with deploy=true must deploy the model, even though its sharing record is written asynchronously. */
    public void testRegisterWithDeployDeploysTheModel() throws IOException {
        Response response = TestHelper
            .makeRequest(ownerClient, "POST", "_plugins/_ml/models/_register", Map.of("deploy", "true"), remoteModelBody(OPENAI_URL), null);
        String modelId = (String) parseResponse(response).get("model_id");
        assertNotNull(modelId);
        awaitModelState(ownerClient, modelId, "DEPLOYED");
    }

    /**
     * A hidden model is registered by the super admin and has no sharing record that grants other users, so predict
     * must not be checked against one. A visible model that is not shared stays denied.
     */
    public void testHiddenModelPredictIsNotDeniedByResourceSharing() throws IOException {
        Response registered = TestHelper
            .makeRequest(adminClient(), "POST", "_plugins/_ml/models/_register", null, remoteModelBody(UNREACHABLE_URL), null);
        String hiddenModelId = (String) parseResponse(registered).get("model_id");
        assertNotNull(hiddenModelId);
        assertEquals(
            Boolean.TRUE,
            parseResponse(TestHelper.makeRequest(adminClient(), "GET", "_plugins/_ml/models/" + hiddenModelId, null, "", null))
                .get("is_hidden")
        );
        TestHelper.makeRequest(adminClient(), "POST", "_plugins/_ml/models/" + hiddenModelId + "/_deploy", null, "", null);
        awaitModelState(adminClient(), hiddenModelId, "DEPLOYED");

        assertReachedTheEndpoint(otherClient, hiddenModelId);

        Response visible = TestHelper
            .makeRequest(ownerClient, "POST", "_plugins/_ml/models/_register", Map.of("deploy", "true"), remoteModelBody(OPENAI_URL), null);
        String visibleModelId = (String) parseResponse(visible).get("model_id");
        awaitModelState(ownerClient, visibleModelId, "DEPLOYED");
        assertForbidden(() -> predict(otherClient, visibleModelId));
    }

    public void testShareeCanPredictASharedModel() throws IOException {
        Response registered = TestHelper
            .makeRequest(ownerClient, "POST", "_plugins/_ml/models/_register", null, remoteModelBody(OPENAI_URL), null);
        String modelId = (String) parseResponse(registered).get("model_id");
        awaitModelState(ownerClient, modelId, "REGISTERED");
        // A deploy copies the trusted endpoints into the model, so this model's predicts stop at the URL check and never
        // leave the cluster
        setTrustedEndpoints("[\"^https://untrusted\\\\.invalid/.*$\"]");
        try {
            TestHelper.makeRequest(ownerClient, "POST", "_plugins/_ml/models/" + modelId + "/_deploy", null, "", null);
            awaitModelState(ownerClient, modelId, "DEPLOYED");
        } finally {
            setTrustedEndpoints("null");
        }
        assertForbidden(() -> predict(otherClient, modelId));

        shareModel(modelId, READ_ONLY, other);

        assertReachedTheEndpoint(otherClient, modelId);
    }

    public void testHiddenModelIsDeployedByAPredict() throws IOException {
        Response registered = TestHelper
            .makeRequest(adminClient(), "POST", "_plugins/_ml/models/_register", null, remoteModelBody(UNREACHABLE_URL), null);
        String hiddenModelId = (String) parseResponse(registered).get("model_id");
        awaitModelState(adminClient(), hiddenModelId, "REGISTERED");

        try {
            predict(otherClient, hiddenModelId);
        } catch (ResponseException e) {
            // The predict that starts the deploy fails, because the model is not deployed yet
        }

        awaitModelState(adminClient(), hiddenModelId, "DEPLOYED");
    }

    public void testReadOnlyShareeCannotChangeTheModel() throws IOException {
        String modelId = registerRemoteModel(ownerClient);
        shareModel(modelId, READ_ONLY, other);

        assertEquals(RestStatus.OK, TestHelper.restStatus(getModel(otherClient, modelId)));
        assertForbidden(() -> updateModel(otherClient, modelId, "renamed_by_other"));
        assertForbidden(() -> deploy(otherClient, modelId));
        assertForbidden(() -> undeploy(otherClient, modelId));
        assertForbidden(() -> undeployMany(otherClient, modelId));
        assertForbidden(() -> deleteModel(otherClient, modelId));
        assertForbidden(() -> createController(otherClient, modelId));
        assertForbidden(() -> share(otherClient, modelId, READ_ONLY, owner));
    }

    public void testReadWriteShareeCanUpdateDeployUndeployAndManageControllers() throws IOException {
        String modelId = registerRemoteModel(ownerClient);
        shareModel(modelId, READ_WRITE, other);

        assertEquals(RestStatus.OK, TestHelper.restStatus(updateModel(otherClient, modelId, "renamed_by_other")));
        assertEquals(RestStatus.OK, TestHelper.restStatus(deploy(otherClient, modelId)));
        awaitModelState(otherClient, modelId, "DEPLOYED");
        assertEquals(RestStatus.OK, TestHelper.restStatus(undeploy(otherClient, modelId)));
        awaitModelState(otherClient, modelId, "UNDEPLOYED");
        assertEquals(RestStatus.OK, TestHelper.restStatus(deploy(otherClient, modelId)));
        awaitModelState(otherClient, modelId, "DEPLOYED");
        assertEquals(RestStatus.OK, TestHelper.restStatus(undeployMany(otherClient, modelId)));
        awaitModelState(otherClient, modelId, "UNDEPLOYED");

        assertEquals(RestStatus.OK, TestHelper.restStatus(createController(otherClient, modelId)));
        assertEquals(RestStatus.OK, TestHelper.restStatus(controller(otherClient, "GET", modelId, "")));
        assertEquals(RestStatus.OK, TestHelper.restStatus(controller(otherClient, "PUT", modelId, CONTROLLER_BODY)));
        assertEquals(RestStatus.OK, TestHelper.restStatus(controller(otherClient, "DELETE", modelId, "")));

        assertForbidden(() -> deleteModel(otherClient, modelId));
        assertForbidden(() -> share(otherClient, modelId, READ_ONLY, owner));
    }

    public void testFullAccessShareeCanShareManageControllersAndDelete() throws IOException {
        String modelId = registerRemoteModel(ownerClient);
        shareModel(modelId, FULL_ACCESS, other);

        assertEquals(RestStatus.OK, TestHelper.restStatus(share(otherClient, modelId, READ_ONLY, "rs_model_third")));
        assertEquals(RestStatus.OK, TestHelper.restStatus(createController(otherClient, modelId)));
        assertEquals(RestStatus.OK, TestHelper.restStatus(controller(otherClient, "GET", modelId, "")));
        assertEquals(RestStatus.OK, TestHelper.restStatus(controller(otherClient, "PUT", modelId, CONTROLLER_BODY)));
        assertEquals(RestStatus.OK, TestHelper.restStatus(controller(otherClient, "DELETE", modelId, "")));
        assertEquals(RestStatus.OK, TestHelper.restStatus(deleteModel(otherClient, modelId)));
    }

    public void testUnsharedUserCannotUseAnyModelApi() throws IOException {
        String modelId = registerRemoteModel(ownerClient);
        assertEquals(RestStatus.OK, TestHelper.restStatus(createController(ownerClient, modelId)));

        assertForbidden(() -> getModel(otherClient, modelId));
        assertForbidden(() -> updateModel(otherClient, modelId, "renamed_by_other"));
        assertForbidden(() -> deploy(otherClient, modelId));
        assertForbidden(() -> undeploy(otherClient, modelId));
        assertForbidden(() -> undeployMany(otherClient, modelId));
        assertForbidden(() -> predict(otherClient, modelId));
        assertForbidden(() -> deleteModel(otherClient, modelId));
        assertForbidden(() -> controller(otherClient, "GET", modelId, ""));
        assertForbidden(() -> controller(otherClient, "PUT", modelId, CONTROLLER_BODY));
        assertForbidden(() -> controller(otherClient, "DELETE", modelId, ""));
        assertForbidden(() -> share(otherClient, modelId, READ_ONLY, other));
        assertFalse(searchModels(otherClient).contains(modelId));
    }

    public void testOnlyAWritableShareeCanUploadAChunk() throws IOException {
        String modelId = registerModelAs(ownerClient);
        assertForbidden(() -> uploadChunk(otherClient, modelId, 0));
        shareModel(modelId, READ_ONLY, other);
        assertForbidden(() -> uploadChunk(otherClient, modelId, 0));
        shareModel(modelId, READ_WRITE, other);
        assertEquals(RestStatus.OK, TestHelper.restStatus(uploadChunk(otherClient, modelId, 0)));
    }

    public void testRegisteringIntoAGroupNeedsReadWriteOnTheGroup() throws IOException {
        String groupId = registerModelGroupAs(ownerClient);
        String body = remoteModelBody(OPENAI_URL).replaceFirst("^\\{", "{\"model_group_id\":\"" + groupId + "\",");
        assertForbidden(() -> registerModel(otherClient, body));
        shareResource(groupId, GROUP_RESOURCE_TYPE, READ_ONLY, other);
        assertForbidden(() -> registerModel(otherClient, body));
        shareResource(groupId, GROUP_RESOURCE_TYPE, READ_WRITE, other);
        String modelId = (String) parseResponse(registerModel(otherClient, body)).get("model_id");
        assertNotNull(modelId);
        awaitModelState(otherClient, modelId, "REGISTERED");
    }

    private void setTrustedEndpoints(String value) throws IOException {
        TestHelper
            .makeRequest(
                adminClient(),
                "PUT",
                "_cluster/settings",
                null,
                "{\"persistent\":{\"plugins.ml_commons.trusted_connector_endpoints_regex\":" + value + "}}",
                null
            );
    }

    /** Predicts and checks that the request passed authorization: the connector then fails to reach its endpoint. */
    private void assertReachedTheEndpoint(RestClient client, String modelId) throws IOException {
        String body = predictBody(client, modelId);
        assertTrue("predict did not reach the connector: " + body, body.contains(ENDPOINT_FAILURE));
    }

    /** Predicts and returns the response body, or the error message when the predict fails. */
    private String predictBody(RestClient client, String modelId) throws IOException {
        try {
            return TestHelper.httpEntityToString(predict(client, modelId).getEntity());
        } catch (ResponseException e) {
            return e.getMessage();
        }
    }

    /**
     * Sharing records are stored with the resource id as the document id, so existence is a get. The sharing index is a
     * protected system index, which is why this needs the super-admin certificate client.
     */
    private boolean hasSharingRecord(String resourceId) throws IOException {
        try {
            Response response = adminClient().performRequest(new Request("GET", "/.plugins-ml-model-sharing/_doc/" + resourceId));
            return RestStatus.OK == TestHelper.restStatus(response);
        } catch (ResponseException e) {
            if (e.getResponse().getStatusLine().getStatusCode() == RestStatus.NOT_FOUND.getStatus()) {
                return false;
            }
            throw e;
        }
    }

    private String registerModelAs(RestClient client) throws IOException {
        String modelGroupId = registerModelGroupAs(client);
        lastModelGroupId = modelGroupId;

        TextEmbeddingModelConfig config = TextEmbeddingModelConfig
            .builder()
            .allConfig("All Config")
            .embeddingDimension(1235)
            .frameworkType(FrameworkType.SENTENCE_TRANSFORMERS)
            .modelType("bert")
            .build();
        MLRegisterModelMetaInput metaInput = MLRegisterModelMetaInput
            .builder()
            .name("rs_model")
            .modelGroupId(modelGroupId)
            .modelFormat(MLModelFormat.TORCH_SCRIPT)
            .modelState(MLModelState.REGISTERING)
            .modelContentHashValue("1234566775")
            .modelContentSizeInBytes(12345L)
            .totalChunks(2)
            .modelConfig(config)
            .build();
        Response metaResponse = TestHelper
            .makeRequest(client, "POST", "_plugins/_ml/models/meta", null, TestHelper.toHttpEntity(metaInput), null);
        String modelId = (String) parseResponse(metaResponse).get("model_id");
        assertNotNull(modelId);

        awaitOwnerAccess(client, modelId);
        return modelId;
    }

    /**
     * The sharing record is written by an index listener, so the owner's own read is the readiness signal: until the
     * record exists the resource check denies everyone, the owner included. A timeout here means the write path never
     * produced a record, which is a product failure rather than a slow test.
     */
    /** Polls a resource until its owner can read it, which is only true once its sharing record exists. */
    private void awaitReadable(RestClient client, String endpoint, String resourceId) throws IOException {
        String last = "no response captured";
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                Response response = TestHelper.makeRequest(client, "GET", endpoint, null, "", null);
                if (RestStatus.OK == TestHelper.restStatus(response)) {
                    return;
                }
            } catch (ResponseException e) {
                last = e.getMessage();
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted waiting for " + resourceId, e);
            }
        }
        fail("the owner could not read " + resourceId + " within 10s. last response: " + last);
    }

    private void awaitOwnerAccess(RestClient client, String modelId) throws IOException {
        String last = "no response captured";
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                if (RestStatus.OK == TestHelper.restStatus(getModel(client, modelId))) {
                    return;
                }
            } catch (ResponseException e) {
                last = e.getMessage();
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted waiting for owner access to " + modelId, e);
            }
        }
        fail(
            "the owner could not read model "
                + modelId
                + " within 10s, so no resource-sharing record was created for it. last response: "
                + last
        );
        return;
    }

    private Response uploadChunk(RestClient client, String modelId, int chunkNumber) throws IOException {
        MLUploadModelChunkInput input = MLUploadModelChunkInput
            .builder()
            .chunkNumber(chunkNumber)
            .content(new byte[] { 1, 3, 4, 5 })
            .modelId(modelId)
            .build();
        return TestHelper
            .makeRequest(
                client,
                "POST",
                "_plugins/_ml/models/" + modelId + "/upload_chunk/" + chunkNumber,
                null,
                TestHelper.toHttpEntity(TestHelper.toJsonString(input)),
                null
            );
    }

    /** Registers a model group and waits until its sharing record, which an index listener writes, lets the owner read it. */
    private String registerModelGroupAs(RestClient client) throws IOException {
        // No legacy access-mode parameters: ml-commons rejects them unless model_access_control_enabled is on, and
        // under resource sharing the model's own sharing record authorizes access, so the legacy mode is irrelevant.
        MLRegisterModelGroupInput groupInput = createRegisterModelGroupInput(
            "rs_group_" + randomAlphaOfLength(6).toLowerCase(Locale.ROOT),
            null,
            null,
            null
        );
        Response groupResponse = TestHelper
            .makeRequest(client, "POST", "_plugins/_ml/model_groups/_register", null, TestHelper.toHttpEntity(groupInput), null);
        String modelGroupId = (String) parseResponse(groupResponse).get("model_group_id");
        assertNotNull(modelGroupId);
        awaitReadable(client, "_plugins/_ml/model_groups/" + modelGroupId, modelGroupId);
        return modelGroupId;
    }

    /**
     * A remote model with an inline connector; deploying it does not call the endpoint. The name is random because a
     * registration without a group joins the auto-created group of the same name, which may belong to another user.
     */
    private String remoteModelBody(String url) {
        return "{\"name\":\"rs_remote_"
            + randomAlphaOfLength(8).toLowerCase(Locale.ROOT)
            + "\",\"function_name\":\"remote\",\"connector\":{\"name\":\"rs_connector\","
            + "\"description\":\"test connector\",\"version\":1,\"protocol\":\"http\",\"parameters\":{\"model\":\"gpt-3.5-turbo\"},"
            + "\"credential\":{\"openAI_key\":\"not-a-key\"},\"actions\":[{\"action_type\":\"predict\",\"method\":\"POST\",\"url\":\""
            + url
            + "\",\"headers\":{\"Authorization\":\"Bearer ${credential.openAI_key}\"},"
            + "\"request_body\":\"{ \\\"model\\\": \\\"${parameters.model}\\\", \\\"messages\\\": ${parameters.messages} }\"}]}}";
    }

    private Response predict(RestClient client, String modelId) throws IOException {
        return TestHelper
            .makeRequest(
                client,
                "POST",
                "_plugins/_ml/models/" + modelId + "/_predict",
                null,
                "{\"parameters\":{\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}}",
                null
            );
    }

    private void awaitModelState(RestClient client, String modelId, String state) throws IOException {
        Object last = "no response captured";
        for (int attempt = 0; attempt < 40; attempt++) {
            try {
                last = parseResponse(getModel(client, modelId)).get("model_state");
                if (state.equals(last)) {
                    return;
                }
            } catch (ResponseException e) {
                last = e.getMessage();
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted waiting for model " + modelId, e);
            }
        }
        fail("model " + modelId + " did not reach " + state + " within 20s. last state: " + last);
    }

    private static final String CONTROLLER_BODY = "{\"user_rate_limiter\":{\"rs_model_other\":{\"limit\":4,\"unit\":\"MINUTES\"}}}";

    /** Registers a remote model that is not deployed and waits until its owner can read it. */
    private String registerRemoteModel(RestClient client) throws IOException {
        Response registered = TestHelper
            .makeRequest(client, "POST", "_plugins/_ml/models/_register", null, remoteModelBody(OPENAI_URL), null);
        String modelId = (String) parseResponse(registered).get("model_id");
        assertNotNull(modelId);
        awaitModelState(client, modelId, "REGISTERED");
        return modelId;
    }

    private Response registerModel(RestClient client, String body) throws IOException {
        return TestHelper.makeRequest(client, "POST", "_plugins/_ml/models/_register", null, body, null);
    }

    private Response deploy(RestClient client, String modelId) throws IOException {
        return TestHelper.makeRequest(client, "POST", "_plugins/_ml/models/" + modelId + "/_deploy", null, "", null);
    }

    private Response undeploy(RestClient client, String modelId) throws IOException {
        return TestHelper.makeRequest(client, "POST", "_plugins/_ml/models/" + modelId + "/_undeploy", null, "", null);
    }

    private Response undeployMany(RestClient client, String modelId) throws IOException {
        return TestHelper.makeRequest(client, "POST", "_plugins/_ml/models/_undeploy", null, "{\"model_ids\":[\"" + modelId + "\"]}", null);
    }

    private Response deleteModel(RestClient client, String modelId) throws IOException {
        return TestHelper.makeRequest(client, "DELETE", "_plugins/_ml/models/" + modelId, null, "", null);
    }

    private Response createController(RestClient client, String modelId) throws IOException {
        return controller(client, "POST", modelId, CONTROLLER_BODY);
    }

    private Response controller(RestClient client, String method, String modelId, String body) throws IOException {
        return TestHelper.makeRequest(client, method, "_plugins/_ml/controllers/" + modelId, null, body, null);
    }

    private Response getModel(RestClient client, String modelId) throws IOException {
        return TestHelper.makeRequest(client, "GET", "_plugins/_ml/models/" + modelId, null, "", null);
    }

    private Response updateModel(RestClient client, String modelId, String newName) throws IOException {
        return TestHelper.makeRequest(client, "PUT", "_plugins/_ml/models/" + modelId, null, "{\"name\":\"" + newName + "\"}", null);
    }

    private String searchModels(RestClient client) throws IOException {
        try {
            Response response = TestHelper
                .makeRequest(client, "POST", "_plugins/_ml/models/_search", null, "{\"query\":{\"match_all\":{}},\"size\":100}", null);
            return TestHelper.httpEntityToString(response.getEntity());
        } catch (ResponseException e) {
            // A search the caller is not allowed to run at all is reported as-is rather than silently treated as empty.
            return "<error: " + e.getMessage() + ">";
        }
    }

    /**
     * Reads a document from a protected system index with the super-admin certificate client, which is the only client
     * allowed to see them. Used to explain a failure rather than to assert on internals.
     */
    private String systemDocument(String index, String documentId) {
        try {
            Response response = adminClient().performRequest(new Request("GET", "/" + index + "/_doc/" + documentId));
            return TestHelper.httpEntityToString(response.getEntity());
        } catch (Exception e) {
            return "<unavailable: " + e.getMessage() + ">";
        }
    }

    private String accessibleModels(RestClient client) throws IOException {
        Response response = TestHelper
            .makeRequest(client, "GET", RESOURCE_LIST_ENDPOINT + "?resource_type=" + MODEL_RESOURCE_TYPE, null, "", null);
        return TestHelper.httpEntityToString(response.getEntity());
    }

    private void shareModel(String modelId, String accessLevel, String targetUser) throws IOException {
        shareResource(modelId, MODEL_RESOURCE_TYPE, accessLevel, targetUser);
    }

    private void shareResource(String resourceId, String resourceType, String accessLevel, String targetUser) throws IOException {
        assertEquals(RestStatus.OK, TestHelper.restStatus(share(ownerClient, resourceId, resourceType, accessLevel, targetUser)));
    }

    private Response share(RestClient client, String modelId, String accessLevel, String targetUser) throws IOException {
        return share(client, modelId, MODEL_RESOURCE_TYPE, accessLevel, targetUser);
    }

    private Response share(RestClient client, String resourceId, String resourceType, String accessLevel, String targetUser)
        throws IOException {
        String payload = "{\"resource_id\":\""
            + resourceId
            + "\",\"resource_type\":\""
            + resourceType
            + "\",\"share_with\":{\""
            + accessLevel
            + "\":{\"users\":[\""
            + targetUser
            + "\"]}}}";
        return TestHelper.makeRequest(client, "PUT", SHARE_ENDPOINT, null, payload, null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseResponse(Response response) throws IOException {
        return gson.fromJson(TestHelper.httpEntityToString(response.getEntity()), Map.class);
    }

    private void assertForbidden(ThrowingRequest request) {
        try {
            Response response = request.run();
            fail("expected 403 but got " + response.getStatusLine().getStatusCode());
        } catch (ResponseException e) {
            assertEquals(RestStatus.FORBIDDEN.getStatus(), e.getResponse().getStatusLine().getStatusCode());
        } catch (IOException e) {
            throw new AssertionError("request failed for a reason other than authorization", e);
        }
    }

    private interface ThrowingRequest {
        Response run() throws IOException;
    }

    /**
     * These assertions only hold when the type is protected, which the integTest cluster does when run with
     * {@code -Dresource_sharing.enabled=true}. A secure cluster without that flag authorizes by role alone, where a user
     * holding {@code ml_full_access} is allowed everything, so every denial below would fail for a reason that has
     * nothing to do with the code under test. Skip rather than report that as a failure.
     */
    private void assumeTypeIsProtected(String resourceType) throws IOException {
        Response response = TestHelper.makeRequest(client(), "GET", "_nodes/settings?flat_settings=true", null, "", null);
        String settings = TestHelper.httpEntityToString(response.getEntity());
        assumeTrue(
            "resource sharing does not protect " + resourceType + " on this cluster; run with -Dresource_sharing.enabled=true",
            settings.contains(resourceType)
        );
    }
}
