/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.transport.model_group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.opensearch.ml.common.utils.StringUtils.SAFE_INPUT_DESCRIPTION;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;

import org.junit.Before;
import org.junit.Test;
import org.opensearch.action.ActionRequest;
import org.opensearch.action.ActionRequestValidationException;
import org.opensearch.common.io.stream.BytesStreamOutput;
import org.opensearch.core.common.io.stream.StreamOutput;
import org.opensearch.ml.common.AccessMode;

public class MLUpdateModelGroupRequestTest {

    private MLUpdateModelGroupInput mlUpdateModelGroupInput;

    @Before
    public void setUp() {

        mlUpdateModelGroupInput = mlUpdateModelGroupInput
            .builder()
            .modelGroupID("modelGroupId")
            .name("name")
            .description("description")
            .backendRoles(Arrays.asList("IT"))
            .modelAccessMode(AccessMode.RESTRICTED)
            .isAddAllBackendRoles(true)
            .build();
    }

    @Test
    public void writeToSuccess() throws IOException {

        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(mlUpdateModelGroupInput).build();
        BytesStreamOutput bytesStreamOutput = new BytesStreamOutput();
        request.writeTo(bytesStreamOutput);
        request = new MLUpdateModelGroupRequest(bytesStreamOutput.bytes().streamInput());
        assertEquals("modelGroupId", request.getUpdateModelGroupInput().getModelGroupID());
        assertEquals("name", request.getUpdateModelGroupInput().getName());
        assertEquals("description", request.getUpdateModelGroupInput().getDescription());
        assertEquals("IT", request.getUpdateModelGroupInput().getBackendRoles().get(0));
        assertEquals(AccessMode.RESTRICTED, request.getUpdateModelGroupInput().getModelAccessMode());
        assertEquals(true, request.getUpdateModelGroupInput().getIsAddAllBackendRoles());
    }

    @Test
    public void validateSuccess() {
        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(mlUpdateModelGroupInput).build();

        assertNull(request.validate());
    }

    @Test
    public void validateWithNullMLUpdateModelGroupInputException() {
        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().build();
        ActionRequestValidationException exception = request.validate();
        assertEquals("Validation Failed: 1: Update Model group input can't be null;", exception.getMessage());
    }

    @Test
    // MLUpdateModelGroupInput check its parameters when created, so exception is not thrown here
    public void validateWithNullMLModelNameException() {
        mlUpdateModelGroupInput.setName(null);
        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(mlUpdateModelGroupInput).build();

        assertNull(request.validate());
        assertNull(request.getUpdateModelGroupInput().getName());
    }

    @Test
    public void fromActionRequestWithMLUpdateModelGroupRequestSuccess() {
        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(mlUpdateModelGroupInput).build();
        assertSame(MLUpdateModelGroupRequest.fromActionRequest(request), request);
    }

    @Test
    public void fromActionRequestWithNonMLUpdateModelGroupRequestSuccess() {
        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(mlUpdateModelGroupInput).build();
        ActionRequest actionRequest = new ActionRequest() {
            @Override
            public ActionRequestValidationException validate() {
                return null;
            }

            @Override
            public void writeTo(StreamOutput out) throws IOException {
                request.writeTo(out);
            }
        };
        MLUpdateModelGroupRequest result = MLUpdateModelGroupRequest.fromActionRequest(actionRequest);
        assertNotSame(result, request);
        assertEquals(request.getUpdateModelGroupInput().getName(), result.getUpdateModelGroupInput().getName());
    }

    @Test(expected = UncheckedIOException.class)
    public void fromActionRequestIOException() {
        ActionRequest actionRequest = new ActionRequest() {
            @Override
            public ActionRequestValidationException validate() {
                return null;
            }

            @Override
            public void writeTo(StreamOutput out) throws IOException {
                throw new IOException("test");
            }
        };
        MLUpdateModelGroupRequest.fromActionRequest(actionRequest);
    }

    @Test
    public void validateWithUnsafeModelGroupName() {
        MLUpdateModelGroupInput unsafeInput = MLUpdateModelGroupInput
            .builder()
            .modelGroupID("modelGroupId")
            .name("<script>bad</script>")  // unsafe input
            .description("safe description")
            .backendRoles(Arrays.asList("IT"))
            .modelAccessMode(AccessMode.RESTRICTED)
            .isAddAllBackendRoles(true)
            .build();

        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(unsafeInput).build();
        ActionRequestValidationException exception = request.validate();
        assertEquals("Validation Failed: 1: Model group name " + SAFE_INPUT_DESCRIPTION + ";", exception.getMessage());
    }

    @Test
    public void validateWithUnsafeModelGroupDescription() {
        MLUpdateModelGroupInput unsafeInput = MLUpdateModelGroupInput
            .builder()
            .modelGroupID("modelGroupId")
            .name("safeName")
            .description("<script>bad</script>")  // unsafe input
            .backendRoles(Arrays.asList("IT"))
            .modelAccessMode(AccessMode.RESTRICTED)
            .isAddAllBackendRoles(true)
            .build();

        MLUpdateModelGroupRequest request = MLUpdateModelGroupRequest.builder().updateModelGroupInput(unsafeInput).build();
        ActionRequestValidationException exception = request.validate();
        assertEquals("Validation Failed: 1: Model group description " + SAFE_INPUT_DESCRIPTION + ";", exception.getMessage());
    }

    @Test
    public void validateWithBlankModelGroupName() {
        for (String name : new String[] { "", "   " }) {
            MLUpdateModelGroupInput input = MLUpdateModelGroupInput.builder().modelGroupID("modelGroupId").name(name).build();
            ActionRequestValidationException exception = MLUpdateModelGroupRequest
                .builder()
                .updateModelGroupInput(input)
                .build()
                .validate();
            assertEquals("Validation Failed: 1: Model group name cannot be blank;", exception.getMessage());
        }
    }

    @Test
    public void validateWithBlankModelGroupDescription() {
        MLUpdateModelGroupInput input = MLUpdateModelGroupInput.builder().modelGroupID("modelGroupId").description("").build();
        assertNull(MLUpdateModelGroupRequest.builder().updateModelGroupInput(input).build().validate());
    }
}
