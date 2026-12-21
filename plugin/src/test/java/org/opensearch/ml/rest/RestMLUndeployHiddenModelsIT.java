/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

import org.junit.Assume;
import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.common.model.MLModelState;
import org.opensearch.ml.utils.TestHelper;

public class RestMLUndeployHiddenModelsIT extends MLCommonsRestTestCase {

    private static final String CONNECTOR = "{\n"
        + "  \"name\": \"Undeploy hidden models connector\",\n"
        + "  \"description\": \"Connector for the undeploy hidden models test\",\n"
        + "  \"version\": 1,\n"
        + "  \"protocol\": \"http\",\n"
        + "  \"parameters\": { \"endpoint\": \"api.openai.com\", \"model\": \"gpt-4o-mini\" },\n"
        + "  \"credential\": { \"openAI_key\": \"dummy\" },\n"
        + "  \"actions\": [\n"
        + "    {\n"
        + "      \"action_type\": \"predict\",\n"
        + "      \"method\": \"POST\",\n"
        + "      \"url\": \"https://${parameters.endpoint}/v1/chat/completions\",\n"
        + "      \"headers\": { \"Authorization\": \"Bearer ${credential.openAI_key}\" },\n"
        + "      \"request_body\": \"{ \\\"model\\\": \\\"${parameters.model}\\\" }\"\n"
        + "    }\n"
        + "  ]\n"
        + "}";

    @Before
    public void setup() throws Exception {
        Assume.assumeFalse("Needs direct system index access, which the security plugin blocks", isHttps());
        RestMLRemoteInferenceIT.disableClusterConnectorAccessControl();
    }

    public void testUndeployOnlyHiddenModels_KeepsOtherModelsDeployed() throws IOException, InterruptedException {
        String visibleModelId = registerRemoteModel(CONNECTOR, "undeploy-hidden-visible", true);
        String hiddenModelId1 = registerRemoteModel(CONNECTOR, "undeploy-hidden-1", true);
        String hiddenModelId2 = registerRemoteModel(CONNECTOR, "undeploy-hidden-2", true);
        markHidden(hiddenModelId1);
        markHidden(hiddenModelId2);

        // The caller isn't a super admin, so every requested model is filtered out as hidden.
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> TestHelper
                .makeRequest(
                    client(),
                    "POST",
                    "/_plugins/_ml/models/_undeploy",
                    null,
                    String.format(Locale.ROOT, "{\"model_ids\": [\"%s\", \"%s\"]}", hiddenModelId1, hiddenModelId2),
                    null
                )
        );

        assertEquals(403, e.getResponse().getStatusLine().getStatusCode());
        assertModelState(visibleModelId, MLModelState.DEPLOYED);
        assertModelState(hiddenModelId1, MLModelState.DEPLOYED);
        assertModelState(hiddenModelId2, MLModelState.DEPLOYED);
    }

    private void markHidden(String modelId) throws IOException {
        TestHelper
            .makeRequest(
                client(),
                "POST",
                "/.plugins-ml-model/_update/" + modelId + "?refresh=true",
                null,
                "{\"doc\": {\"is_hidden\": true}}",
                null
            );
    }

    // Read the stored model: the get model API doesn't return hidden models to a caller that isn't a super admin.
    private void assertModelState(String modelId, MLModelState expected) throws IOException {
        Response response = TestHelper.makeRequest(client(), "GET", "/.plugins-ml-model/_doc/" + modelId, null, "", null);
        Map<String, Object> source = (Map<String, Object>) parseResponseToMap(response).get("_source");
        assertEquals("Unexpected model_state for " + modelId, expected.name(), source.get("model_state"));
    }
}
