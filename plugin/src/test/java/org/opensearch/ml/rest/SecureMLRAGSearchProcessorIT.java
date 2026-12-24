/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import static org.opensearch.ml.utils.TestHelper.makeRequest;

import java.io.IOException;
import java.util.List;

import org.apache.hc.core5.http.HttpHost;
import org.junit.After;
import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.client.RestClient;
import org.opensearch.commons.rest.SecureRestClientBuilder;

public class SecureMLRAGSearchProcessorIT extends MLCommonsRestTestCase {

    private static final String INDEX_NAME = "secure_rag_index";
    private static final String PIPELINE_NAME = "secure_rag_pipeline";
    private static final String SEARCH_ROLE = "secure_rag_search";

    private String otherUser = "rag_other_user";
    private RestClient otherUserClient;

    @Before
    public void setup() throws IOException {
        if (!isHttps()) {
            throw new IllegalArgumentException("Secure Tests are running but HTTPS is not set");
        }
        String otherUserPw = SecureMLRestIT.generatePassword(otherUser);
        createUser(otherUser, otherUserPw, List.of());
        otherUserClient = new SecureRestClientBuilder(getClusterHosts().toArray(new HttpHost[0]), isHttps(), otherUser, otherUserPw)
            .setSocketTimeout(60000)
            .build();
        createSearchRole(SEARCH_ROLE, INDEX_NAME);
        createRoleMapping(SEARCH_ROLE, List.of(otherUser));
        createRoleMapping("ml_full_access", List.of(otherUser));

        makeRequest(client(), "PUT", "/" + INDEX_NAME + "/_doc/1?refresh=true", null, "{\"text\":\"Lincoln was a president\"}", null);
        // Memory access is checked before the model is called, so the model does not have to exist.
        String pipeline = "{\"response_processors\":[{\"retrieval_augmented_generation\":"
            + "{\"model_id\":\"unused\",\"context_field_list\":[\"text\"]}}]}";
        makeRequest(client(), "PUT", "/_search/pipeline/" + PIPELINE_NAME, null, pipeline, null);
    }

    @After
    public void deleteUserSetup() throws IOException {
        otherUserClient.close();
        deleteUser(otherUser);
    }

    public void testOtherUsersMemoryIdDenied() throws IOException {
        Response response = makeRequest(client(), "POST", "/_plugins/_ml/memory", null, "{\"name\":\"private\"}", null);
        String memoryId = (String) parseResponseToMap(response).get("memory_id");
        String message = "{\"input\":\"who is lincoln\",\"response\":\"a president\"}";
        makeRequest(client(), "POST", "/_plugins/_ml/memory/" + memoryId + "/messages", null, message, null);

        String query = "{\"query\":{\"match_all\":{}},\"ext\":{\"generative_qa_parameters\":"
            + "{\"llm_model\":\"unused\",\"llm_question\":\"who is lincoln\",\"memory_id\":\""
            + memoryId
            + "\"}}}";
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> searchWithPipeline(otherUserClient, INDEX_NAME, PIPELINE_NAME, query)
        );
        assertEquals(401, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains("User [" + otherUser + "] does not have access to memory " + memoryId));
    }
}
