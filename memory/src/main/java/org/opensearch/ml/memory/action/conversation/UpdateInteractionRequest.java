/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.memory.action.conversation;

import static org.opensearch.action.ValidateActions.addValidationError;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.INTERACTIONS_ADDITIONAL_INFO_FIELD;
import static org.opensearch.ml.common.conversation.ConversationalIndexConstants.INTERACTIONS_RESPONSE_FIELD;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;

import org.opensearch.OpenSearchParseException;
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
public class UpdateInteractionRequest extends ActionRequest {
    private String interactionId;
    private Map<String, Object> updateContent;

    // The updatable fields and the type each must have.
    private static final Map<String, Class<?>> FIELD_TYPES = Map
        .of(INTERACTIONS_RESPONSE_FIELD, String.class, INTERACTIONS_ADDITIONAL_INFO_FIELD, Map.class);

    @Builder
    public UpdateInteractionRequest(String interactionId, Map<String, Object> updateContent) {
        this.interactionId = interactionId;
        this.updateContent = filterUpdateContent(updateContent);
    }

    public UpdateInteractionRequest(StreamInput in) throws IOException {
        super(in);
        this.interactionId = in.readString();
        this.updateContent = filterUpdateContent(in.readMap());
    }

    @Override
    public void writeTo(StreamOutput out) throws IOException {
        super.writeTo(out);
        out.writeString(this.interactionId);
        out.writeMap(this.getUpdateContent());
    }

    @Override
    public ActionRequestValidationException validate() {
        ActionRequestValidationException exception = null;

        if (this.interactionId == null) {
            exception = addValidationError("interaction id can't be null", exception);
        }
        if (this.updateContent == null) {
            exception = addValidationError("Update Interaction content can't be null", exception);
        }

        return exception;
    }

    public static UpdateInteractionRequest parse(XContentParser parser, String interactionId) throws IOException {
        Map<String, Object> dataAsMap = null;
        dataAsMap = parser.map();

        if (dataAsMap == null) {
            throw new OpenSearchParseException("Failed to parse UpdateInteractionRequest due to Null update content");
        }

        return UpdateInteractionRequest.builder().interactionId(interactionId).updateContent(dataAsMap).build();
    }

    public static UpdateInteractionRequest fromActionRequest(ActionRequest actionRequest) {
        if (actionRequest instanceof UpdateInteractionRequest) {
            return (UpdateInteractionRequest) actionRequest;
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); OutputStreamStreamOutput osso = new OutputStreamStreamOutput(baos)) {
            actionRequest.writeTo(osso);
            try (StreamInput input = new InputStreamStreamInput(new ByteArrayInputStream(baos.toByteArray()))) {
                return new UpdateInteractionRequest(input);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("failed to parse ActionRequest into UpdateInteractionRequest", e);
        }
    }

    private Map<String, Object> filterUpdateContent(Map<String, Object> updateContent) {
        if (updateContent == null) {
            return new HashMap<>();
        }
        Map<String, Object> filteredContent = new HashMap<>();
        for (Map.Entry<String, Object> entry : updateContent.entrySet()) {
            Class<?> expectedType = FIELD_TYPES.get(entry.getKey());
            if (expectedType == null) {
                continue;
            }
            // A null would clear the field. Clearing isn't supported: a message without a response can't be sent between nodes.
            if (entry.getValue() == null) {
                throw new IllegalArgumentException(entry.getKey() + " can't be null");
            }
            // A value of another type would be stored, but the message then can't be read back: getting or listing it fails.
            if (!expectedType.isInstance(entry.getValue())) {
                throw new IllegalArgumentException(
                    entry.getKey() + (expectedType == String.class ? " must be a string" : " must be an object")
                );
            }
            filteredContent.put(entry.getKey(), entry.getValue());
        }
        return filteredContent;
    }
}
