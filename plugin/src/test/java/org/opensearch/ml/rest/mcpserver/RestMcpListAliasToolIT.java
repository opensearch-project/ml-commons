/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest.mcpserver;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.opensearch.client.Response;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.rest.MLCommonsRestTestCase;
import org.opensearch.ml.utils.TestHelper;

import com.google.common.collect.ImmutableList;

public class RestMcpListAliasToolIT extends MLCommonsRestTestCase {
    private static final String INDEX_1 = "mcp-alias-it-000001";
    private static final String INDEX_2 = "mcp-alias-it-000002";

    @Before
    public void setup() throws IOException {
        Response response = TestHelper
            .makeRequest(
                client(),
                "PUT",
                "_cluster/settings",
                null,
                "{\"persistent\":{\"" + MLCommonsSettings.ML_COMMONS_MCP_SERVER_ENABLED.getKey() + "\":true}}",
                ImmutableList.of(new BasicHeader(HttpHeaders.USER_AGENT, ""))
            );
        assertEquals(200, response.getStatusLine().getStatusCode());

        String toolRegistrationBody = """
            {
                "tools": [
                    {
                        "name": "ListAliasTool",
                        "type": "ListAliasTool"
                    }
                ]
            }
            """;
        Response registerResponse = postJson("/_plugins/_ml/mcp/tools/_register", toolRegistrationBody);
        assertEquals(200, registerResponse.getStatusLine().getStatusCode());

        TestHelper
            .makeRequest(client(), "PUT", "/" + INDEX_1, null, "{\"aliases\":{\"mcp-alias-it-logs\":{},\"mcp-alias-it-all\":{}}}", null);
        TestHelper.makeRequest(client(), "PUT", "/" + INDEX_2, null, "{\"aliases\":{\"mcp-alias-it-logs\":{}}}", null);
    }

    @After
    public void cleanup() throws IOException {
        postJson("/_plugins/_ml/mcp/tools/_remove", "[\"ListAliasTool\"]");
        TestHelper.makeRequest(client(), "DELETE", "/" + INDEX_1 + "," + INDEX_2, null, "", null);
    }

    @Test
    public void testListAliasToolThroughMcp() throws IOException {
        Response toolsListResponse = postJson("/_plugins/_ml/mcp", """
            {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}}
            """);
        assertEquals(200, toolsListResponse.getStatusLine().getStatusCode());
        assertTrue(TestHelper.httpEntityToString(toolsListResponse.getEntity()).contains("ListAliasTool"));

        assertEquals("[\"mcp-alias-it-all\",\"mcp-alias-it-logs\"]", callListAliasTool("[\"mcp-alias-it-*\"]"));
        assertEquals("[\"mcp-alias-it-logs\"]", callListAliasTool("[\"mcp-alias-it-l*\"]"));
    }

    @Test
    public void testListAliasToolThroughMcpWithMalformedAliasesReturnsError() throws IOException {
        Response response = postJson("/_plugins/_ml/mcp", """
            {
                "jsonrpc": "2.0",
                "id": 3,
                "method": "tools/call",
                "params": {"name": "ListAliasTool", "arguments": {"aliases": "mcp-alias-it-logs"}}
            }
            """);
        Map<String, Object> responseMap = gson.fromJson(TestHelper.httpEntityToString(response.getEntity()), Map.class);
        Map<String, Object> result = (Map<String, Object>) responseMap.get("result");
        assertTrue(responseMap.get("error") != null || Boolean.TRUE.equals(result.get("isError")));
    }

    private String callListAliasTool(String aliasesJson) throws IOException {
        Response response = postJson(
            "/_plugins/_ml/mcp",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"ListAliasTool\","
                + "\"arguments\":{\"aliases\":"
                + aliasesJson
                + "}}}"
        );
        assertEquals(200, response.getStatusLine().getStatusCode());
        Map<String, Object> responseMap = gson.fromJson(TestHelper.httpEntityToString(response.getEntity()), Map.class);
        Map<String, Object> result = (Map<String, Object>) responseMap.get("result");
        assertFalse((Boolean) result.get("isError"));
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals(1, content.size());
        return (String) content.get(0).get("text");
    }

    private Response postJson(String endpoint, String body) throws IOException {
        return TestHelper
            .makeRequest(
                client(),
                "POST",
                endpoint,
                null,
                body,
                ImmutableList.of(new BasicHeader(HttpHeaders.CONTENT_TYPE, "application/json"))
            );
    }
}
