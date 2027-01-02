/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.engine.tools;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.ml.common.CommonValue.TOOL_INPUT_SCHEMA_FIELD;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.admin.indices.alias.get.GetAliasesRequest;
import org.opensearch.action.admin.indices.alias.get.GetAliasesResponse;
import org.opensearch.cluster.metadata.AliasMetadata;
import org.opensearch.core.action.ActionListener;
import org.opensearch.ml.common.spi.tools.Tool;
import org.opensearch.transport.client.AdminClient;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.IndicesAdminClient;

public class ListAliasToolTests {
    @Mock
    private Client client;
    @Mock
    private AdminClient adminClient;
    @Mock
    private IndicesAdminClient indicesAdminClient;

    private Tool tool;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        when(adminClient.indices()).thenReturn(indicesAdminClient);
        when(client.admin()).thenReturn(adminClient);

        ListAliasTool.Factory.getInstance().init(client);
        tool = ListAliasTool.Factory.getInstance().create(Collections.emptyMap());
    }

    @Test
    public void test_getType() {
        assertEquals("ListAliasTool", tool.getType());
        assertEquals("ListAliasTool", tool.getName());
        assertEquals("ListAliasTool", ListAliasTool.Factory.getInstance().getDefaultType());
    }

    @Test
    public void test_getDefaultAttributes() {
        Map<String, Object> attributes = tool.getAttributes();
        assertEquals(ListAliasTool.DEFAULT_INPUT_SCHEMA, attributes.get(TOOL_INPUT_SCHEMA_FIELD));
        assertEquals(false, attributes.get(ListAliasTool.STRICT_FIELD));
        assertEquals(ListAliasTool.DEFAULT_ATTRIBUTES, ListAliasTool.Factory.getInstance().getDefaultAttributes());
    }

    @Test
    public void test_factoryDefaults() {
        assertEquals(ListAliasTool.DEFAULT_DESCRIPTION, ListAliasTool.Factory.getInstance().getDefaultDescription());
        assertEquals(ListAliasTool.DEFAULT_DESCRIPTION, tool.getDescription());
        assertEquals(null, ListAliasTool.Factory.getInstance().getDefaultVersion());
    }

    @Test
    public void test_validate() {
        assertTrue(tool.validate(Collections.emptyMap()));
        assertTrue(tool.validate(Map.of("aliases", "[\"a\"]")));
        assertEquals(false, tool.validate(null));
    }

    @Test
    public void test_run_withoutParameters_requestsAllAliases() {
        mockGetAliases(response(Map.of("index-1", List.of("alias-b", "alias-a"))));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        assertEquals("[\"alias-a\",\"alias-b\"]", captureResponse(listener));
        assertArrayEquals(new String[0], captureRequest().aliases());
    }

    @Test
    public void test_run_withEmptyArray_requestsAllAliases() {
        mockGetAliases(response(Map.of("index-1", List.of("alias-a"))));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(Map.of("aliases", "[]"), listener);

        assertEquals("[\"alias-a\"]", captureResponse(listener));
        assertArrayEquals(new String[0], captureRequest().aliases());
    }

    @Test
    public void test_run_withBlankAliases_requestsAllAliases() {
        mockGetAliases(response(Map.of("index-1", List.of("alias-a"))));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(Map.of("aliases", "  "), listener);

        assertEquals("[\"alias-a\"]", captureResponse(listener));
        assertArrayEquals(new String[0], captureRequest().aliases());
    }

    @Test
    public void test_run_withExactAlias_passesAliasToRequest() {
        mockGetAliases(response(Map.of("index-1", List.of("logs"))));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(Map.of("aliases", "[\"logs\"]"), listener);

        assertEquals("[\"logs\"]", captureResponse(listener));
        assertArrayEquals(new String[] { "logs" }, captureRequest().aliases());
    }

    @Test
    public void test_run_withWildcardAndMultiplePatterns_passesPatternsToRequest() {
        mockGetAliases(response(Map.of("index-1", List.of("logs-app", "metrics-host"))));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(Map.of("aliases", "[\"logs-*\", \"metrics-?ost\", \"-logs-debug\"]"), listener);

        assertEquals("[\"logs-app\",\"metrics-host\"]", captureResponse(listener));
        assertArrayEquals(new String[] { "logs-*", "metrics-?ost", "-logs-debug" }, captureRequest().aliases());
    }

    @Test
    public void test_run_withInputJson_extractsAliases() {
        mockGetAliases(response(Map.of("index-1", List.of("logs"))));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(Map.of("input", "{\"aliases\":[\"logs-*\"]}"), listener);

        assertEquals("[\"logs\"]", captureResponse(listener));
        assertArrayEquals(new String[] { "logs-*" }, captureRequest().aliases());
    }

    @Test
    public void test_run_deduplicatesAliasesAcrossIndices() {
        Map<String, List<String>> aliases = new HashMap<>();
        aliases.put("logs-000001", List.of("logs", "all"));
        aliases.put("logs-000002", List.of("logs"));
        aliases.put("logs-000003", List.of("logs", "all"));
        mockGetAliases(response(aliases));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        assertEquals("[\"all\",\"logs\"]", captureResponse(listener));
    }

    @Test
    public void test_run_sortsAliasesAlphabetically() {
        Map<String, List<String>> aliases = new HashMap<>();
        aliases.put("index-1", List.of("zeta", "alpha"));
        aliases.put("index-2", List.of("Mid", "beta"));
        mockGetAliases(response(aliases));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        assertEquals("[\"Mid\",\"alpha\",\"beta\",\"zeta\"]", captureResponse(listener));
    }

    @Test
    public void test_run_withEmptyResponse_returnsEmptyArray() {
        mockGetAliases(response(Collections.emptyMap()));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        assertEquals("[]", captureResponse(listener));
    }

    @Test
    public void test_run_withIndexWithoutAliases_returnsEmptyArray() {
        mockGetAliases(response(Map.of("index-1", List.of())));
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        assertEquals("[]", captureResponse(listener));
    }

    @Test
    public void test_run_withInvalidJson_failsWithoutCallingClient() {
        verifyRejected("[\"logs\"");
    }

    @Test
    public void test_run_withNonArray_failsWithoutCallingClient() {
        verifyRejected("logs-*");
        verifyRejected("{\"a\":1}");
    }

    @Test
    public void test_run_withNonStringItems_failsWithoutCallingClient() {
        verifyRejected("[1, 2]");
        verifyRejected("[\"logs\", null]");
        verifyRejected("[[\"logs\"]]");
    }

    @Test
    public void test_run_withBlankItems_failsWithoutCallingClient() {
        verifyRejected("[\"\"]");
        verifyRejected("[\"logs\", \"  \"]");
    }

    @Test
    public void test_run_whenClientFails_propagatesFailure() {
        RuntimeException failure = new RuntimeException("get aliases failed");
        doAnswer(invocation -> {
            ActionListener<GetAliasesResponse> actionListener = invocation.getArgument(1);
            actionListener.onFailure(failure);
            return null;
        }).when(indicesAdminClient).getAliases(any(GetAliasesRequest.class), any());
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        verify(listener).onFailure(failure);
        verify(listener, never()).onResponse(any());
    }

    @Test
    public void test_run_whenClientThrows_propagatesFailure() {
        RuntimeException failure = new RuntimeException("client unavailable");
        doAnswer(invocation -> { throw failure; }).when(indicesAdminClient).getAliases(any(GetAliasesRequest.class), any());
        ActionListener<String> listener = mock(ActionListener.class);

        tool.run(new HashMap<>(), listener);

        verify(listener).onFailure(failure);
    }

    @Test
    public void test_run_withOutputParser() {
        Map<String, Object> params = new HashMap<>();
        params.put("output_processors", Arrays.asList(Map.of("type", "regex_replace", "pattern", "logs", "replacement", "events")));
        Tool parsedTool = ListAliasTool.Factory.getInstance().create(params);
        mockGetAliases(response(Map.of("index-1", List.of("logs", "metrics"))));
        ActionListener<String> listener = mock(ActionListener.class);

        parsedTool.run(new HashMap<>(), listener);

        assertEquals("[\"events\",\"metrics\"]", captureResponse(listener));
    }

    private void verifyRejected(String aliases) {
        ActionListener<String> listener = mock(ActionListener.class);
        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);

        tool.run(Map.of("aliases", aliases), listener);

        verify(listener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof IllegalArgumentException);
        verify(listener, never()).onResponse(any());
        verify(indicesAdminClient, never()).getAliases(any(GetAliasesRequest.class), any());
    }

    private GetAliasesResponse response(Map<String, List<String>> aliasesByIndex) {
        Map<String, List<AliasMetadata>> metadata = new HashMap<>();
        aliasesByIndex
            .forEach((index, aliases) -> metadata.put(index, aliases.stream().map(a -> AliasMetadata.builder(a).build()).toList()));
        return new GetAliasesResponse(metadata);
    }

    private void mockGetAliases(GetAliasesResponse response) {
        doAnswer(invocation -> {
            ActionListener<GetAliasesResponse> actionListener = invocation.getArgument(1);
            actionListener.onResponse(response);
            return null;
        }).when(indicesAdminClient).getAliases(any(GetAliasesRequest.class), any());
    }

    private GetAliasesRequest captureRequest() {
        ArgumentCaptor<GetAliasesRequest> captor = ArgumentCaptor.forClass(GetAliasesRequest.class);
        verify(indicesAdminClient).getAliases(captor.capture(), any());
        return captor.getValue();
    }

    private String captureResponse(ActionListener<String> listener) {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(listener).onResponse(captor.capture());
        return captor.getValue();
    }
}
