/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.input.execute.anomalylocalization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.junit.Test;
import org.opensearch.common.io.stream.BytesStreamOutput;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.common.io.stream.NamedWriteableAwareStreamInput;
import org.opensearch.core.common.io.stream.NamedWriteableRegistry;
import org.opensearch.core.common.io.stream.StreamInput;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.search.SearchModule;
import org.opensearch.search.aggregations.AggregationBuilder;
import org.opensearch.search.aggregations.AggregationBuilders;

public class AnomalyLocalizationInputTests {

    @Test
    public void testXContentFullObject() throws Exception {
        AnomalyLocalizationInput input = new AnomalyLocalizationInput(
            "indexName",
            Arrays.asList("attribute"),
            Arrays.asList(AggregationBuilders.max("max").field("field"), AggregationBuilders.min("min").field("field")),
            "@timestamp",
            0L,
            10L,
            1L,
            2,
            Optional.of(3L),
            Optional.of(QueryBuilders.matchAllQuery())
        );
        XContentBuilder builder = XContentFactory.jsonBuilder();
        builder = input.toXContent(builder, null);
        String json = builder.toString();

        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(
                new NamedXContentRegistry(new SearchModule(Settings.EMPTY, Collections.emptyList()).getNamedXContents()),
                null,
                json
            );
        parser.nextToken();
        AnomalyLocalizationInput newInput = AnomalyLocalizationInput.parse(parser);

        assertEquals(input, newInput);
    }

    @Test
    public void testXContentMissingAnomalyStartFilter() throws Exception {
        AnomalyLocalizationInput input = new AnomalyLocalizationInput(
            "indexName",
            Arrays.asList("attribute"),
            Arrays.asList(AggregationBuilders.max("max").field("field")),
            "@timestamp",
            0L,
            10L,
            1L,
            2,
            Optional.empty(),
            Optional.empty()
        );
        XContentBuilder builder = XContentFactory.jsonBuilder();
        builder = input.toXContent(builder, null);
        String json = builder.toString();

        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(
                new NamedXContentRegistry(new SearchModule(Settings.EMPTY, Collections.emptyList()).getNamedXContents()),
                null,
                json
            );
        parser.nextToken();
        AnomalyLocalizationInput newInput = AnomalyLocalizationInput.parse(parser);

        assertEquals(input, newInput);
    }

    private static final String VALID_FIELDS =
        "\"attribute_field_names\":[\"host\"],\"time_field_name\":\"t\",\"start_time\":0,\"end_time\":10";
    private static final String AGGREGATIONS = "\"aggregations\":[{\"sum\":{\"sum\":{\"field\":\"v\"}}}]";

    private static AnomalyLocalizationInput parseJson(String json) throws Exception {
        XContentParser parser = XContentType.JSON
            .xContent()
            .createParser(
                new NamedXContentRegistry(new SearchModule(Settings.EMPTY, Collections.emptyList()).getNamedXContents()),
                null,
                json
            );
        parser.nextToken();
        return AnomalyLocalizationInput.parse(parser);
    }

    private static void assertRejected(String json, String message) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> parseJson(json));
        assertEquals(message, e.getMessage());
    }

    @Test
    public void testParseRejectsMissingOrEmptyAggregations() {
        String rest = "\"index_name\":\"idx\"," + VALID_FIELDS + ",\"min_time_interval\":1,\"num_outputs\":2";
        assertRejected("{" + rest + "}", "aggregations can't be empty");
        assertRejected("{" + rest + ",\"aggregations\":[]}", "aggregations can't be empty");
        assertRejected("{}", "index_name can't be null or blank");
    }

    @Test
    public void testParseRejectsMissingOrBlankIndexName() {
        String rest = VALID_FIELDS + "," + AGGREGATIONS + ",\"min_time_interval\":1,\"num_outputs\":2";
        assertRejected("{" + rest + "}", "index_name can't be null or blank");
        assertRejected("{\"index_name\":\" \"," + rest + "}", "index_name can't be null or blank");
    }

    @Test
    public void testParseRejectsNonPositiveMinTimeIntervalAndNumOutputs() {
        String rest = "\"index_name\":\"idx\"," + VALID_FIELDS + "," + AGGREGATIONS;
        assertRejected("{" + rest + ",\"num_outputs\":2}", "min_time_interval must be positive");
        assertRejected("{" + rest + ",\"min_time_interval\":0,\"num_outputs\":2}", "min_time_interval must be positive");
        assertRejected("{" + rest + ",\"min_time_interval\":1}", "num_outputs must be positive");
        assertRejected("{" + rest + ",\"min_time_interval\":1,\"num_outputs\":-1}", "num_outputs must be positive");
    }

    @Test
    public void testConstructorRejectsInvalidValues() {
        List<AggregationBuilder> aggs = Arrays.asList(AggregationBuilders.max("max").field("field"));
        assertCtorRejected(" ", aggs, 1L, 2, "index_name can't be null or blank");
        assertCtorRejected("idx", Collections.emptyList(), 1L, 2, "aggregations can't be empty");
        assertCtorRejected("idx", null, 1L, 2, "aggregations can't be empty");
        assertCtorRejected("idx", aggs, 0L, 2, "min_time_interval must be positive");
        assertCtorRejected("idx", aggs, 1L, 0, "num_outputs must be positive");
    }

    private void assertCtorRejected(String index, List<AggregationBuilder> aggs, long interval, int outputs, String message) {
        IllegalArgumentException e = assertThrows(
            IllegalArgumentException.class,
            () -> new AnomalyLocalizationInput(
                index,
                Arrays.asList("attribute"),
                aggs,
                "@timestamp",
                0L,
                10L,
                interval,
                outputs,
                Optional.empty(),
                Optional.empty()
            )
        );
        assertEquals(message, e.getMessage());
    }

    @Test
    public void testWriteable() throws Exception {
        AnomalyLocalizationInput input = new AnomalyLocalizationInput(
            "indexName",
            Arrays.asList("attribute"),
            Arrays.asList(AggregationBuilders.max("max").field("field"), AggregationBuilders.min("min").field("field")),
            "@timestamp",
            0L,
            10L,
            1L,
            2,
            Optional.of(3L),
            Optional.of(QueryBuilders.matchAllQuery())
        );

        BytesStreamOutput out = new BytesStreamOutput();
        input.writeTo(out);
        StreamInput in = new NamedWriteableAwareStreamInput(
            out.bytes().streamInput(),
            new NamedWriteableRegistry(new SearchModule(Settings.EMPTY, Collections.emptyList()).getNamedWriteables())
        );
        AnomalyLocalizationInput newInput = new AnomalyLocalizationInput(in);

        assertEquals(input, newInput);
    }
}
