/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.memory.action.conversation;

import static org.opensearch.action.ValidateActions.addValidationError;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.META_ADDITIONAL_INFO_FIELD;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.META_NAME_FIELD;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionRequestValidationException;
import org.opensearch.core.common.io.stream.InputStreamStreamInput;
import org.opensearch.core.common.io.stream.OutputStreamStreamOutput;
import org.opensearch.core.common.io.stream.StreamInput;
import org.opensearch.core.common.io.stream.StreamOutput;
import org.opensearch.core.xcontent.XContentParser;

import lombok.Builder;
import lombok.Getter;

@Getter
public class UpdateConversationRequest extends ActionRequest {
    private String conversationId;
    private Map<String, Object> updateContent;

    private static final Set<String> allowedList = new HashSet<>(Arrays.asList(META_NAME_FIELD, META_ADDITIONAL_INFO_FIELD));

    @Builder
    public UpdateConversationRequest(String conversationId, Map<String, Object> updateContent) {
        this.conversationId = conversationId;
        this.updateContent = filterUpdateContent(updateContent);
    }

    public UpdateConversationRequest(StreamInput in) throws IOException {
        super(in);
        this.conversationId = in.readString();
        this.updateContent = filterUpdateContent(in.readMap());
    }

    @Override
    public void writeTo(StreamOutput out) throws IOException {
        super.writeTo(out);
        out.writeString(this.conversationId);
        out.writeMap(this.getUpdateContent());
    }

    @Override
    public ActionRequestValidationException validate() {
        ActionRequestValidationException exception = null;

        if (this.conversationId == null) {
            exception = addValidationError("conversation id can't be null", exception);
        }
        if (this.updateContent == null) {
            exception = addValidationError("Update conversation content can't be null", exception);
        }

        return exception;
    }

    public static UpdateConversationRequest parse(XContentParser parser, String conversationId) throws IOException {
        Map<String, Object> dataAsMap = null;
        dataAsMap = parser.map();

        return UpdateConversationRequest.builder().conversationId(conversationId).updateContent(dataAsMap).build();
    }

    public static UpdateConversationRequest fromActionRequest(ActionRequest actionRequest) {
        if (actionRequest instanceof UpdateConversationRequest) {
            return (UpdateConversationRequest) actionRequest;
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); OutputStreamStreamOutput osso = new OutputStreamStreamOutput(baos)) {
            actionRequest.writeTo(osso);
            try (StreamInput input = new InputStreamStreamInput(new ByteArrayInputStream(baos.toByteArray()))) {
                return new UpdateConversationRequest(input);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("failed to parse ActionRequest into UpdateConversationRequest", e);
        }
    }

    private Map<String, Object> filterUpdateContent(Map<String, Object> updateContent) {
        if (updateContent == null) {
            return new HashMap<>();
        }
        Map<String, Object> filteredContent = new HashMap<>();
        for (Map.Entry<String, Object> entry : updateContent.entrySet()) {
            if (!allowedList.contains(entry.getKey())) {
                continue;
            }
            // A null would clear the field. Clearing isn't supported: a memory without a name can't be sent between nodes.
            if (entry.getValue() == null) {
                throw new IllegalArgumentException(entry.getKey() + " can't be null");
            }
            filteredContent.put(entry.getKey(), entry.getValue());
        }
        return filteredContent;
    }
}
