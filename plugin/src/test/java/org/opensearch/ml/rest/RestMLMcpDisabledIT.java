/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;

import org.junit.After;
import org.opensearch.client.ResponseException;
import org.opensearch.ml.utils.TestHelper;

/**
 * The MCP APIs return 403, not 500, while the MCP server or MCP connector feature is disabled (#5466).
 */
public class RestMLMcpDisabledIT extends MLCommonsRestTestCase {

    private static final String MCP_SERVER_ENABLED = "plugins.ml_commons.mcp_server_enabled";
    private static final String MCP_CONNECTOR_ENABLED = "plugins.ml_commons.mcp_connector_enabled";

    @After
    public void resetSettings() throws IOException {
        updateClusterSettings(MCP_SERVER_ENABLED, null);
        updateClusterSettings(MCP_CONNECTOR_ENABLED, null);
    }

    public void testMcpServerApisForbiddenWhenDisabled() throws IOException {
        updateClusterSettings(MCP_SERVER_ENABLED, false);
        String message = "The MCP server is not enabled";

        assertForbidden("GET", "/_plugins/_ml/mcp/tools/_list", null, message);
        assertForbidden("POST", "/_plugins/_ml/mcp/tools/_register", "{\"tools\": [{\"type\": \"ListIndexTool\"}]}", message);
        assertForbidden("POST", "/_plugins/_ml/mcp/tools/_remove", "[\"ListIndexTool\"]", message);
        assertForbidden("POST", "/_plugins/_ml/mcp/tools/_update", "{\"tools\": [{\"name\": \"ListIndexTool\"}]}", message);
        assertForbidden("POST", "/_plugins/_ml/mcp", "{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"tools/list\"}", message);
    }

    public void testMcpConnectorApisForbiddenWhenDisabled() throws IOException {
        updateClusterSettings(MCP_CONNECTOR_ENABLED, false);
        String message = "The MCP connector is not enabled";

        assertForbidden("GET", "/_plugins/_ml/connectors/missing/tools", null, message);
        String agent = "{\"name\": \"mcp agent\", \"type\": \"flow\", \"tools\": [{\"type\": \"ListIndexTool\"}],"
            + " \"parameters\": {\"mcp_connectors\": \"[{\\\"mcp_connector_id\\\": \\\"missing\\\"}]\"}}";
        assertForbidden("POST", "/_plugins/_ml/agents/_register", agent, message);
    }

    private void assertForbidden(String method, String uri, String body, String message) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, 403, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
