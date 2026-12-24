/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.opensearch.client.Response;
import org.opensearch.ml.common.conversation.ActionConstants;
import org.opensearch.ml.common.settings.MLCommonsSettings;
import org.opensearch.ml.utils.TestHelper;

/**
 * Integration tests for {@code GET /_plugins/_ml/memory/message/{message_id}/traces}.
 */
public class RestMemoryGetTracesActionIT extends MLCommonsRestTestCase {

    @Before
    public void enableMemoryFeature() throws IOException {
        request(
            "PUT",
            "_cluster/settings",
            Map.of(),
            Map.of("persistent", Map.of(MLCommonsSettings.ML_COMMONS_MEMORY_FEATURE_ENABLED.getKey(), true))
        );
    }

    public void testGetTracesOrdered() throws IOException {
        String memoryId = createMemory();
        String messageId = createMessage(memoryId, "question");
        String otherMessageId = createMessage(memoryId, "other question");
        // Created out of order, so the order of creation can't pass for the order of trace_number
        String third = createTrace(memoryId, messageId, 3);
        String first = createTrace(memoryId, messageId, 1);
        String second = createTrace(memoryId, messageId, 2);
        createTrace(memoryId, otherMessageId, 1);

        Map<String, Object> response = getTraces(messageId, Map.of());

        List<Map<String, Object>> traces = traces(response);
        assertEquals(List.of(first, second, third), messageIds(traces));
        assertFalse(response.containsKey(ActionConstants.NEXT_TOKEN_FIELD));
        for (int i = 0; i < traces.size(); i++) {
            Map<String, Object> trace = traces.get(i);
            assertEquals(i + 1, ((Number) trace.get(ActionConstants.TRACE_NUMBER_FIELD)).intValue());
            assertEquals(messageId, trace.get(ActionConstants.PARENT_INTERACTION_ID_FIELD));
            assertEquals(memoryId, trace.get(ActionConstants.CONVERSATION_ID_FIELD));
        }
    }

    public void testGetTracesPagination() throws IOException {
        String memoryId = createMemory();
        String messageId = createMessage(memoryId, "question");
        List<String> traceIds = new ArrayList<>();
        for (int traceNumber = 1; traceNumber <= 5; traceNumber++) {
            traceIds.add(createTrace(memoryId, messageId, traceNumber));
        }

        Map<String, Object> firstPage = getTraces(messageId, Map.of(ActionConstants.REQUEST_MAX_RESULTS_FIELD, "2"));
        assertEquals(traceIds.subList(0, 2), messageIds(traces(firstPage)));
        assertEquals(2, nextToken(firstPage));

        Map<String, Object> secondPage = getTraces(messageId, pageParams(2, nextToken(firstPage)));
        assertEquals(traceIds.subList(2, 4), messageIds(traces(secondPage)));
        assertEquals(4, nextToken(secondPage));

        Map<String, Object> lastPage = getTraces(messageId, pageParams(2, nextToken(secondPage)));
        assertEquals(traceIds.subList(4, 5), messageIds(traces(lastPage)));
        assertFalse(lastPage.containsKey(ActionConstants.NEXT_TOKEN_FIELD));
    }

    public void testGetTracesNone() throws IOException {
        String memoryId = createMemory();
        String messageId = createMessage(memoryId, "question");

        Map<String, Object> response = getTraces(messageId, Map.of());

        assertEquals(List.of(), traces(response));
        assertFalse(response.containsKey(ActionConstants.NEXT_TOKEN_FIELD));
    }

    private String createMemory() throws IOException {
        Map<String, Object> response = request("POST", ActionConstants.CREATE_CONVERSATION_REST_PATH, Map.of(), Map.of("name", "traces"));
        return (String) response.get(ActionConstants.CONVERSATION_ID_FIELD);
    }

    private String createMessage(String memoryId, String input) throws IOException {
        return createMessage(memoryId, Map.of(ActionConstants.INPUT_FIELD, input, ActionConstants.AI_RESPONSE_FIELD, "answer"));
    }

    private String createTrace(String memoryId, String parentMessageId, int traceNumber) throws IOException {
        return createMessage(
            memoryId,
            Map
                .of(
                    ActionConstants.INPUT_FIELD,
                    "step " + traceNumber,
                    ActionConstants.PARENT_INTERACTION_ID_FIELD,
                    parentMessageId,
                    ActionConstants.TRACE_NUMBER_FIELD,
                    traceNumber
                )
        );
    }

    private String createMessage(String memoryId, Map<String, Object> body) throws IOException {
        String path = ActionConstants.CREATE_INTERACTION_REST_PATH.replace("{memory_id}", memoryId);
        return (String) request("POST", path, Map.of(), body).get(ActionConstants.RESPONSE_INTERACTION_ID_FIELD);
    }

    private Map<String, Object> getTraces(String messageId, Map<String, String> params) throws IOException {
        return request("GET", ActionConstants.GET_TRACES_REST_PATH.replace("{message_id}", messageId), params, null);
    }

    private Map<String, String> pageParams(int maxResults, int nextToken) {
        return Map
            .of(
                ActionConstants.REQUEST_MAX_RESULTS_FIELD,
                String.valueOf(maxResults),
                ActionConstants.NEXT_TOKEN_FIELD,
                String.valueOf(nextToken)
            );
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> traces(Map<String, Object> response) {
        return (List<Map<String, Object>>) response.get(ActionConstants.RESPONSE_TRACES_LIST_FIELD);
    }

    private List<String> messageIds(List<Map<String, Object>> messages) {
        return messages.stream().map(message -> (String) message.get(ActionConstants.RESPONSE_INTERACTION_ID_FIELD)).toList();
    }

    private int nextToken(Map<String, Object> response) {
        return ((Number) response.get(ActionConstants.NEXT_TOKEN_FIELD)).intValue();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> request(String method, String path, Map<String, String> params, Map<String, Object> body)
        throws IOException {
        String jsonBody = body == null ? "" : gson.toJson(body);
        Response response = TestHelper.makeRequest(client(), method, path, params, jsonBody, null);
        return gson.fromJson(TestHelper.httpEntityToString(response.getEntity()), Map.class);
    }
}
