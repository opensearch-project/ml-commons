/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.utils;

import static org.opensearch.core.xcontent.XContentParserUtils.ensureExpectedToken;

import java.io.IOException;
import java.util.Map;

import org.opensearch.core.xcontent.XContentParser;

/**
 * Reads object fields from request bodies. {@link XContentParser#map()} doesn't check the token: it returns an empty
 * map for a string, so the value is lost, and on an array it leaves the parser inside the array, so the rest of the
 * body is misread.
 */
public final class ParserUtils {

    private ParserUtils() {}

    /**
     * Reads the current value as a map, or rejects it if it is neither an object nor {@code null}. {@code null} is
     * read the same way as before.
     */
    public static Map<String, Object> parseObject(XContentParser parser) throws IOException {
        ensureObjectOrNull(parser);
        return parser.map();
    }

    /**
     * Like {@link #parseObject}, with the values read as strings.
     */
    public static Map<String, String> parseStringObject(XContentParser parser) throws IOException {
        ensureObjectOrNull(parser);
        return parser.mapStrings();
    }

    private static void ensureObjectOrNull(XContentParser parser) throws IOException {
        if (parser.currentToken() != XContentParser.Token.VALUE_NULL) {
            ensureExpectedToken(XContentParser.Token.START_OBJECT, parser.currentToken(), parser);
        }
    }
}
