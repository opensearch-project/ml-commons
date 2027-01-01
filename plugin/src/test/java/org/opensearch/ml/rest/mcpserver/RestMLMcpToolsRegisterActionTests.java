/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest.mcpserver;

import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.settings.MLCommonsSettings.ML_COMMONS_MCP_SERVER_ENABLED;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExpectedException;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.ActionRequestValidationException;
import org.opensearch.cluster.node.DiscoveryNode;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.settings.ClusterSettings;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.xcontent.MediaType;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.ml.common.settings.MLFeatureEnabledSetting;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.ml.engine.tools.ListIndexTool;
import org.opensearch.rest.RestRequest;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.test.rest.FakeRestRequest;
import org.opensearch.transport.client.node.NodeClient;

import com.google.common.collect.ImmutableMap;

public class RestMLMcpToolsRegisterActionTests extends OpenSearchTestCase {

    private RestMLMcpToolsRegisterAction restMLRegisterMcpToolsAction;

    private final String registerToolRequest =
        """
            {
                "tools": [
                    {
                        "type": "ListIndexTool",
                        "name": "MyListIndexTool",
                        "description": "This is my first list index tool",
                        "parameters": {},
                        "attributes": {
                            "schema": {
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

    @Mock(answer = RETURNS_DEEP_STUBS)
    private ClusterService clusterService;

    private Map<String, Tool.Factory> toolFactories = new HashMap<>();
    private DiscoveryNode discoveryNode = mock(DiscoveryNode.class);

    @Mock
    private MLFeatureEnabledSetting mlFeatureEnabledSetting;

    @Rule
    public ExpectedException exceptionRule = ExpectedException.none();

    @Before
    public void setUp() throws Exception {
        super.setUp();
        MockitoAnnotations.openMocks(this);
        toolFactories.put("ListIndexTool", ListIndexTool.Factory.getInstance());
        when(discoveryNode.getId()).thenReturn("mockId");
        when(clusterService.state().nodes().getNodes()).thenReturn(ImmutableMap.of("mockId", discoveryNode));
        Settings settings = Settings.builder().put(ML_COMMONS_MCP_SERVER_ENABLED.getKey(), true).build();
        when(clusterService.getSettings()).thenReturn(settings);
        when(clusterService.getClusterSettings()).thenReturn(new ClusterSettings(settings, Set.of(ML_COMMONS_MCP_SERVER_ENABLED)));
        restMLRegisterMcpToolsAction = new RestMLMcpToolsRegisterAction(toolFactories, clusterService, mlFeatureEnabledSetting);
        when(mlFeatureEnabledSetting.isMcpServerEnabled()).thenReturn(true);
    }

    @Test
    public void test_doExecute_featureFlagDisabled() throws IOException {
        exceptionRule.expect(OpenSearchStatusException.class);
        exceptionRule
            .expectMessage("The MCP server is not enabled. To enable, please update the setting plugins.ml_commons.mcp_server_enabled");
        when(mlFeatureEnabledSetting.isMcpServerEnabled()).thenReturn(false);
        RestMLMcpToolsRegisterAction restMLMcpToolsRegisterAction = new RestMLMcpToolsRegisterAction(
            toolFactories,
            clusterService,
            mlFeatureEnabledSetting
        );
        BytesReference bytesReference = BytesReference.fromByteBuffer(ByteBuffer.wrap("".getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLMcpToolsRegisterAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_prepareRequest_successful() throws IOException {
        BytesReference bytesReference = BytesReference
            .fromByteBuffer(ByteBuffer.wrap(registerToolRequest.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_prepareRequest_nullToolName() throws IOException {
        exceptionRule.expect(ActionRequestValidationException.class);
        exceptionRule.expectMessage("tool name can not be null or blank");
        String registerToolRequest = """
            {
                "tools": [
                    {
                        "type": "ListIndexTool",
                        "name": null
                    }
                ]
            }
            """;
        BytesReference bytesReference = BytesReference
            .fromByteBuffer(ByteBuffer.wrap(registerToolRequest.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_prepareRequest_blankToolName() throws IOException {
        exceptionRule.expect(ActionRequestValidationException.class);
        exceptionRule.expectMessage("tool name can not be null or blank");
        String registerToolRequest = """
            {
                "tools": [
                    {
                        "type": "ListIndexTool",
                        "name": "   "
                    }
                ]
            }
            """;
        BytesReference bytesReference = BytesReference
            .fromByteBuffer(ByteBuffer.wrap(registerToolRequest.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_doExecute_withDuplicateToolNames() throws IOException {
        exceptionRule.expect(ActionRequestValidationException.class);
        exceptionRule.expectMessage("duplicate tool name: MyListIndexTool found in the request");
        String registerToolRequest = """
            {
                "tools": [
                    {
                        "type": "ListIndexTool",
                        "name": "MyListIndexTool"
                    },
                     {
                        "type": "ListIndexTool",
                        "name": "MyListIndexTool"
                    }
                ]
            }
            """;
        BytesReference bytesReference = BytesReference
            .fromByteBuffer(ByteBuffer.wrap(registerToolRequest.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_doExecute_withUnrecognizedToolName() throws IOException {
        exceptionRule.expect(ActionRequestValidationException.class);
        exceptionRule.expectMessage("Validation Failed: 1: Unrecognized tool in request");
        String registerToolRequest = """
            {
                "tools": [
                    {
                        "type": "NotRealTool",
                        "name": "NotRealTool"
                    }
                ]
            }
            """;
        BytesReference bytesReference = BytesReference
            .fromByteBuffer(ByteBuffer.wrap(registerToolRequest.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_prepareRequest_toolListIsNull() throws IOException {
        exceptionRule.expect(IllegalArgumentException.class);
        String emptyToolListRequest = """
            {
                "tools": []
            }
            """;
        BytesReference bytesReference = BytesReference
            .fromByteBuffer(ByteBuffer.wrap(emptyToolListRequest.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_prepareRequest_hasUnrecognizedTool() throws IOException {
        exceptionRule.expect(IllegalArgumentException.class);
        String unrecognizedTool =
            """
                {
                    "tools": [
                        {
                            "name": "PPLTool",
                            "description": "Use this tool to transfer natural language to generate PPL and execute PPL to query inside. Use this tool after you know the index name, otherwise, call IndexRoutingTool first. The input parameters are: {index:IndexName, question:UserQuestion}",
                            "parameters": {
                                "model_type": "FINETUNE",
                                "model_id": "${your_model_id}"
                            },
                            "attributes": {
                                "input_schema": {
                                    "type": "object",
                                    "properties": {
                                        "parameters": {
                                            "type": "object",
                                            "question": {
                                                "type": "string"
                                            },
                                            "index": {
                                                "type": "string"
                                            }
                                        }
                                    },
                                    "required": [
                                        "question",
                                        "index"
                                    ]
                                }
                            }
                        }
                    ]
                }
                """;
        BytesReference bytesReference = BytesReference.fromByteBuffer(ByteBuffer.wrap(unrecognizedTool.getBytes(StandardCharsets.UTF_8)));
        RestRequest restRequest = new FakeRestRequest.Builder(NamedXContentRegistry.EMPTY)
            .withContent(bytesReference, MediaType.fromMediaType(XContentType.JSON.mediaType()))
            .build();
        restMLRegisterMcpToolsAction.prepareRequest(restRequest, mock(NodeClient.class));
    }

    @Test
    public void test_getName() {
        assertEquals("ml_register_mcp_tools_action", restMLRegisterMcpToolsAction.getName());
    }

    @Test
    public void test_routes() {
        Set<String> expectedRoutes = Set.of("POST /_plugins/_ml/mcp/tools/_register");
        Set<String> routes = restMLRegisterMcpToolsAction
            .routes()
            .stream()
            .map(r -> r.getMethod().name() + " " + r.getPath())
            .collect(Collectors.toSet());
        assertEquals(expectedRoutes, routes);
    }
}
