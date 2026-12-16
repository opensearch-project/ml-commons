/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import lombok.Getter;

public enum AccessMode {
    PUBLIC("public"),
    PRIVATE("private"),
    RESTRICTED("restricted");

    @Getter
    private String value;

    AccessMode(String value) {
        this.value = value;
    }

    private static final Map<String, AccessMode> cache = new HashMap<>();

    static {
        for (AccessMode modelAccessMode : values()) {
            cache.put(modelAccessMode.value, modelAccessMode);
        }
    }

    /**
     * Returns the access mode for a value, ignoring case, or null for a null value.
     * @throws IllegalArgumentException for any other value. HashMap.get returns null for an unknown key rather than
     * throwing, so an unknown value used to be dropped as if it were missing.
     */
    public static AccessMode from(String value) {
        if (value == null) {
            return null;
        }
        AccessMode accessMode = cache.get(value.toLowerCase(Locale.ROOT));
        if (accessMode == null) {
            throw new IllegalArgumentException("Wrong access value [" + value + "], must be one of public, private, restricted");
        }
        return accessMode;
    }
}
