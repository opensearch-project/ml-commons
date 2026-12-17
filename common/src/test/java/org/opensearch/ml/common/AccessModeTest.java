/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class AccessModeTest {

    @Test
    public void from_KnownValue() {
        assertEquals(AccessMode.PUBLIC, AccessMode.from("public"));
        assertEquals(AccessMode.PRIVATE, AccessMode.from("private"));
        assertEquals(AccessMode.RESTRICTED, AccessMode.from("restricted"));
    }

    @Test
    public void from_IgnoresCase() {
        assertEquals(AccessMode.PRIVATE, AccessMode.from("PRIVATE"));
        assertEquals(AccessMode.RESTRICTED, AccessMode.from("Restricted"));
    }

    @Test
    public void from_Null_ReturnsNull() {
        assertNull(AccessMode.from(null));
    }

    @Test
    public void from_UnknownValue_Throws() {
        for (String value : new String[] { "privte", "", "all" }) {
            IllegalArgumentException e = assertThrows(
                "value=[" + value + "]",
                IllegalArgumentException.class,
                () -> AccessMode.from(value)
            );
            assertEquals("Wrong access value [" + value + "], must be one of public, private, restricted", e.getMessage());
        }
    }
}
