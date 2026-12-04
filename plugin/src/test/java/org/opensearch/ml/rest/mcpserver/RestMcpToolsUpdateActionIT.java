/*
 * Copyright 2023 Aryn
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.opensearch.ml.rest.mcpserver;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.rest.MLCommonsRestTestCase;
import org.opensearch.ml.utils.TestHelper;

import com.google.common.collect.ImmutableList;

public class RestMcpToolsUpdateActionIT extends MLCommonsRestTestCase {

    @Before
    public void setupFeatureSettings() throws IOException {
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
    }

    public void testUpdateMcpTools() throws IOException {
        String registerReqBody =
            """
                {
                    "tools": [
                        {
                            "name": "ListIndexTool",
                            "type": "ListIndexTool",
                            "description": "initial description",
                            "attributes": {
                                "input_schema": {
                                    "type": "object",
                                    "properties": {
                                        "indices": {
                                            "type": "array",
                                            "items": {
                                                "type": "string"
                                            },
                                            "description": "OpenSearch index name list, separated by comma. for example: [\\"index1\\", \\"index2\\"], use empty array [] to list all indices in the cluster"
                                        }
                                    },
                                    "additionalProperties": false
                                }
                            }
                        }
                    ]
                }
                """;
        Response registerResponse = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/mcp/tools/_register", null, registerReqBody, null);
        assert (registerResponse != null);
        assert (TestHelper.restStatus(registerResponse) == RestStatus.OK);
        HttpEntity registerResponseEntity = registerResponse.getEntity();
        String registerResString = TestHelper.httpEntityToString(registerResponseEntity);
        assertTrue(registerResString.contains("created"));

        String requestBody =
            """
                {
                    "tools": [
                        {
                            "name": "ListIndexTool",
                            "type": "ListIndexTool",
                            "description": "updated description",
                            "attributes": {
                                "input_schema": {
                                    "type": "object",
                                    "properties": {
                                        "indices": {
                                            "type": "array",
                                            "items": {
                                                "type": "string"
                                            },
                                            "description": "OpenSearch index name list, separated by comma. for example: [\\"index1\\", \\"index2\\"], use empty array [] to list all indices in the cluster"
                                        }
                                    },
                                    "additionalProperties": false
                                }
                            }
                        }
                    ]
                }
                """;
        Response response = TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/mcp/tools/_update", null, requestBody, null);
        assert (response != null);
        assert (TestHelper.restStatus(response) == RestStatus.OK);
        HttpEntity httpEntity = response.getEntity();
        String entityString = TestHelper.httpEntityToString(httpEntity);
        assertTrue(entityString.contains("updated"));

        Response listResponse = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/mcp/tools/_list", null, "", null);
        assert (listResponse != null);
        assert (TestHelper.restStatus(listResponse) == RestStatus.OK);
        HttpEntity listHttpEntity = listResponse.getEntity();
        String listEntityString = TestHelper.httpEntityToString(listHttpEntity);
        assertTrue(listEntityString.contains("ListIndexTool"));
        assertTrue(listEntityString.contains("updated description"));
    }

    @SuppressWarnings("unchecked")
    public void testUpdateReplacesParametersAndAttributes() throws IOException {
        String registerReqBody = """
            {
                "tools": [
                    {
                        "name": "ReplaceFieldsTool",
                        "type": "ListIndexTool",
                        "description": "initial description",
                        "parameters": { "kept": "v1", "removed": "v2" },
                        "attributes": {
                            "input_schema": {
                                "type": "object",
                                "properties": {
                                    "indices": { "type": "array", "items": { "type": "string" } },
                                    "removed_arg": { "type": "string" }
                                }
                            }
                        }
                    }
                ]
            }
            """;
        Response registerResponse = TestHelper
            .makeRequest(client(), "POST", "/_plugins/_ml/mcp/tools/_register", null, registerReqBody, null);
        assertEquals(RestStatus.OK, TestHelper.restStatus(registerResponse));

        String updateReqBody = """
            {
                "tools": [
                    {
                        "name": "ReplaceFieldsTool",
                        "parameters": { "kept": "v1" },
                        "attributes": {
                            "input_schema": {
                                "type": "object",
                                "properties": {
                                    "indices": { "type": "array", "items": { "type": "string" } }
                                }
                            }
                        }
                    }
                ]
            }
            """;
        Response updateResponse = TestHelper.makeRequest(client(), "POST", "/_plugins/_ml/mcp/tools/_update", null, updateReqBody, null);
        assertEquals(RestStatus.OK, TestHelper.restStatus(updateResponse));

        Response listResponse = TestHelper.makeRequest(client(), "GET", "/_plugins/_ml/mcp/tools/_list", null, "", null);
        Map<String, Object> listMap = parseResponseToMap(listResponse);
        Map<String, Object> tool = ((List<Map<String, Object>>) listMap.get("tools"))
            .stream()
            .filter(t -> "ReplaceFieldsTool".equals(t.get("name")))
            .findFirst()
            .orElseThrow();
        assertEquals(Map.of("kept", "v1"), tool.get("parameters"));
        Map<String, Object> inputSchema = (Map<String, Object>) ((Map<String, Object>) tool.get("attributes")).get("input_schema");
        assertEquals(Set.of("indices"), ((Map<String, Object>) inputSchema.get("properties")).keySet());
        assertEquals("ListIndexTool", tool.get("type"));
        assertEquals("initial description", tool.get("description"));
    }
}
