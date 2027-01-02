/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.ml.rest.RestBaseAgentToolsIT;
import org.opensearch.ml.utils.TestHelper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import lombok.extern.log4j.Log4j2;

@Log4j2
public class ListAliasToolIT extends RestBaseAgentToolsIT {
    private String agentId;

    @Before
    public void setUpCluster() throws Exception {
        registerListAliasFlowAgent();
        createIndexWithAliases("list-alias-it-000001", "list-alias-it-logs", "list-alias-it-all");
        createIndexWithAliases("list-alias-it-000002", "list-alias-it-logs");
        createIndexWithAliases("list-alias-it-metrics-000001", "list-alias-it-metrics");
    }

    private void registerListAliasFlowAgent() throws Exception {
        String requestBody = Files
            .readString(
                Path.of(this.getClass().getClassLoader().getResource("org/opensearch/ml/tools/ListAliasAgentRegistration.json").toURI())
            );
        registerMLAgent(client(), requestBody, response -> agentId = (String) response.get("agent_id"));
    }

    private void createIndexWithAliases(String index, String... aliases) throws IOException {
        StringBuilder aliasesJson = new StringBuilder();
        for (String alias : aliases) {
            aliasesJson.append(aliasesJson.length() == 0 ? "" : ",").append("\"").append(alias).append("\":{}");
        }
        TestHelper.makeRequest(client(), "PUT", "/" + index, null, "{\"aliases\":{" + aliasesJson + "}}", null);
    }

    private JsonArray executeAgent(String parameters) throws IOException {
        Response response = TestHelper
            .makeRequest(
                client(),
                "POST",
                "/_plugins/_ml/agents/" + agentId + "/_execute",
                null,
                "{\"parameters\":" + parameters + "}",
                null
            );
        return JsonParser.parseString(extractResult(TestHelper.httpEntityToString(response.getEntity()))).getAsJsonArray();
    }

    public void testListAllAliasesAreDeduplicatedAndSorted() throws IOException {
        List<String> aliases = new ArrayList<>();
        executeAgent("{}").forEach(element -> aliases.add(element.getAsString()));
        assertTrue(aliases.containsAll(List.of("list-alias-it-all", "list-alias-it-logs", "list-alias-it-metrics")));
        assertEquals(new ArrayList<>(new TreeSet<>(aliases)), aliases);
    }

    public void testListAliasesWithWildcard() throws IOException {
        JsonArray aliases = executeAgent("{\"aliases\":\"[\\\"list-alias-it-l*\\\"]\"}");
        assertEquals("[\"list-alias-it-logs\"]", aliases.toString());
    }

    public void testListAliasesWithMultiplePatterns() throws IOException {
        JsonArray aliases = executeAgent("{\"aliases\":\"[\\\"list-alias-it-a*\\\",\\\"list-alias-it-metrics\\\"]\"}");
        assertEquals("[\"list-alias-it-all\",\"list-alias-it-metrics\"]", aliases.toString());
    }

    public void testListAliasesWithMalformedInputFails() {
        expectThrows(Exception.class, () -> executeAgent("{\"aliases\":\"list-alias-it-logs\"}"));
    }

    private String extractResult(String responseStr) {
        JsonArray output = JsonParser
            .parseString(responseStr)
            .getAsJsonObject()
            .get("inference_results")
            .getAsJsonArray()
            .get(0)
            .getAsJsonObject()
            .get("output")
            .getAsJsonArray();
        for (JsonElement element : output) {
            if ("response".equals(element.getAsJsonObject().get("name").getAsString())) {
                return element.getAsJsonObject().get("result").getAsString();
            }
        }
        return null;
    }
}
