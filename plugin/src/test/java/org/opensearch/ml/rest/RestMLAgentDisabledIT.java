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
 * The agent framework, agentic search template and execute tool APIs return 403, not 500, while their feature is
 * disabled (#5481).
 */
public class RestMLAgentDisabledIT extends MLCommonsRestTestCase {

    private static final String AGENT_FRAMEWORK_ENABLED = "plugins.ml_commons.agent_framework_enabled";
    private static final String AGENTIC_SEARCH_TEMPLATE_ENABLED = "plugins.ml_commons.agentic_search_template_enabled";
    private static final String EXECUTE_TOOLS_ENABLED = "plugins.ml_commons.execute_tools_enabled";

    @After
    public void resetSettings() throws IOException {
        updateClusterSettings(AGENT_FRAMEWORK_ENABLED, null);
        updateClusterSettings(AGENTIC_SEARCH_TEMPLATE_ENABLED, null);
        updateClusterSettings(EXECUTE_TOOLS_ENABLED, null);
    }

    public void testAgentApisForbiddenWhenAgentFrameworkDisabled() throws IOException {
        updateClusterSettings(AGENT_FRAMEWORK_ENABLED, false);
        String agentMessage = "Agent Framework is currently disabled";
        String templateMessage = "Agent framework is disabled";

        assertForbidden("GET", "/_plugins/_ml/agents/missing", null, agentMessage);
        assertForbidden("DELETE", "/_plugins/_ml/agents/missing", null, agentMessage);
        assertForbidden("POST", "/_plugins/_ml/agents/_search", "{\"query\": {\"match_all\": {}}}", agentMessage);
        assertForbidden("POST", "/_plugins/_ml/agents/_register", "{\"name\": \"a\", \"type\": \"flow\"}", agentMessage);
        assertForbidden("PUT", "/_plugins/_ml/agents/missing", "{\"name\": \"a\"}", agentMessage);
        assertForbidden("POST", "/_plugins/_ml/agents/missing/_execute", "{\"parameters\": {}}", agentMessage);
        assertForbidden("GET", "/_plugins/_ml/insights/missing/STATISTICAL_DATA", null, agentMessage);
        assertForbidden("GET", "/_plugins/_ml/index_insight_config/", null, agentMessage);
        assertForbidden("PUT", "/_plugins/_ml/index_insight_config/", "{\"is_enable\": true}", agentMessage);

        assertForbidden("GET", "/_plugins/_ml/context_management", null, templateMessage);
        assertForbidden("GET", "/_plugins/_ml/context_management/missing", null, templateMessage);
        assertForbidden("POST", "/_plugins/_ml/context_management/missing", "{\"hooks\": {}}", templateMessage);
        assertForbidden("PUT", "/_plugins/_ml/context_management/missing", "{\"hooks\": {}}", templateMessage);
        assertForbidden("DELETE", "/_plugins/_ml/context_management/missing", null, templateMessage);
        assertForbidden("GET", "/_plugins/_ml/agentic_search_templates", null, templateMessage);
    }

    public void testAgenticSearchTemplateApisForbiddenWhenDisabled() throws IOException {
        updateClusterSettings(AGENTIC_SEARCH_TEMPLATE_ENABLED, false);
        String message = "The agentic search template APIs are not enabled";

        assertForbidden("GET", "/_plugins/_ml/agentic_search_templates", null, message);
        assertForbidden("GET", "/_plugins/_ml/agentic_search_templates/missing", null, message);
        assertForbidden("POST", "/_plugins/_ml/agentic_search_templates", "{\"name\": \"t\"}", message);
        assertForbidden("PUT", "/_plugins/_ml/agentic_search_templates/missing", "{\"name\": \"t\"}", message);
        assertForbidden("DELETE", "/_plugins/_ml/agentic_search_templates/missing", null, message);
    }

    public void testExecuteToolForbiddenWhenDisabled() throws IOException {
        updateClusterSettings(EXECUTE_TOOLS_ENABLED, false);
        assertForbidden(
            "POST",
            "/_plugins/_ml/tools/_execute/ListIndexTool",
            "{\"parameters\": {}}",
            "The Execute Tool API is not enabled"
        );
    }

    private void assertForbidden(String method, String uri, String body, String message) {
        ResponseException e = assertThrows(ResponseException.class, () -> TestHelper.makeRequest(client(), method, uri, null, body, null));
        assertEquals(method + " " + uri, 403, e.getResponse().getStatusLine().getStatusCode());
        assertTrue(e.getMessage(), e.getMessage().contains(message));
    }
}
