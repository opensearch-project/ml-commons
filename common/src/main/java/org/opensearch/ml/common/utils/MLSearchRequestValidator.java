/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.common.utils;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.apache.lucene.search.BooleanClause;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.DeprecationHandler;
import org.opensearch.core.xcontent.MediaTypeRegistry;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.BoostingQueryBuilder;
import org.opensearch.index.query.ConstantScoreQueryBuilder;
import org.opensearch.index.query.DisMaxQueryBuilder;
import org.opensearch.index.query.NestedQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.QueryBuilderVisitor;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.index.query.functionscore.FunctionScoreQueryBuilder;
import org.opensearch.ml.common.MLModel;
import org.opensearch.ml.common.connector.HttpConnector;
import org.opensearch.search.aggregations.AggregationBuilder;
import org.opensearch.search.aggregations.AggregatorFactories;
import org.opensearch.search.aggregations.PipelineAggregationBuilder;
import org.opensearch.search.aggregations.bucket.composite.CompositeAggregationBuilder;
import org.opensearch.search.aggregations.bucket.composite.CompositeValuesSourceBuilder;
import org.opensearch.search.aggregations.bucket.filter.FilterAggregationBuilder;
import org.opensearch.search.aggregations.bucket.filter.FiltersAggregationBuilder;
import org.opensearch.search.aggregations.bucket.filter.FiltersAggregator;
import org.opensearch.search.aggregations.bucket.terms.TermsAggregationBuilder;
import org.opensearch.search.aggregations.metrics.TopHitsAggregationBuilder;
import org.opensearch.search.aggregations.support.ValuesSourceAggregationBuilder;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.collapse.CollapseBuilder;
import org.opensearch.search.fetch.StoredFieldsContext;
import org.opensearch.search.fetch.subphase.FieldAndFormat;
import org.opensearch.search.fetch.subphase.highlight.HighlightBuilder;
import org.opensearch.search.rescore.QueryRescorerBuilder;
import org.opensearch.search.rescore.RescorerBuilder;
import org.opensearch.search.sort.FieldSortBuilder;
import org.opensearch.search.sort.NestedSortBuilder;
import org.opensearch.search.sort.ScoreSortBuilder;
import org.opensearch.search.sort.SortBuilder;

/**
 * Validates caller-supplied search requests on ML Commons search APIs.
 *
 * <p>These APIs apply their result filtering (owner, backend roles, memory container, conversation,
 * hidden flag) through {@code query()}. This class checks that a request only uses search features
 * that operate on the documents {@code query()} matches, and rejects anything else with a 400 before
 * the API runs the search.
 *
 * <p>Top-level fields are checked against an allowlist ({@link #ALLOWED_SEARCH_SOURCE_FIELDS}), so a
 * search feature added to OpenSearch later is rejected until it has been reviewed. Within the allowed
 * fields:
 * <ul>
 *   <li>{@code aggregations}: rejected, or limited to types that only aggregate the documents the
 *   query matches ({@link AggregationPolicy}).</li>
 *   <li>{@code sort}: field and {@code _score} sorts only.</li>
 *   <li>Every query in the request (in {@code query}, {@code post_filter}, {@code rescore}, highlight,
 *   nested sort filters and {@code filter} / {@code filters} aggregations) must be one of
 *   {@link #ALLOWED_QUERY_TYPES}. Query types that read other documents ({@code more_like_this},
 *   {@code geo_shape} with an indexed shape), run scripts, models or agents ({@code script_score},
 *   {@code neural}, {@code agentic}), or score with index-wide statistics (Learning to Rank) do their work
 *   before the API's filter applies, so they are rejected, as is any query type added later until it has
 *   been reviewed. A {@code terms} lookup is rejected too: the REST layer resolves it first with the
 *   caller's own permissions ({@code MLSearchLookupResolver}), so only a lookup it could not resolve reaches
 *   this check. {@code neural} and {@code neural_sparse} are accepted on an API that names its embedding
 *   model, when they use that model. {@code inner_hits} is rejected on a {@code nested} query and in
 *   {@code collapse}. Queries are found by walking the parsed request, not by field name, so a parameter or
 *   aggregation that happens to use one of these names is left alone.</li>
 *   <li>Fields the API excludes from {@code _source}, such as the connector credential, cannot be
 *   returned through {@code fields}, {@code docvalue_fields}, {@code stored_fields},
 *   {@code highlight}, field {@code sort}, {@code collapse} or aggregation fields, including through
 *   wildcard patterns that could match them.</li>
 * </ul>
 * On the request itself, a search pipeline and {@code scroll} are rejected.
 *
 * <p>An API that applies no per-document access filter uses {@link AggregationPolicy#UNFILTERED}, which also
 * accepts features that read beyond the query, such as {@code global} aggregations and {@code profile}.
 *
 * <p>Allowed queries only narrow the documents the API's filter selects. Their scores still use term statistics
 * from the whole shard (BM25 document frequency), and {@code knn} picks its nearest neighbors before the API's
 * filter applies, so a score or hit count can hint at documents the caller cannot see; this is a known, much weaker
 * signal than the statistics queries rejected here. Except under {@link AggregationPolicy#UNFILTERED},
 * {@code explain} and {@code profile} are not
 * on the allowlist because their output describes the rewritten query, and a multi-term query (for
 * example {@code prefix} or {@code wildcard}) is rewritten using terms from the whole index, not only
 * from the documents the API's filter selects.
 *
 * <p>This check is deliberately broader than the shared common-utils {@code SearchSourceCheck}: it accepts the
 * aggregations Dashboards uses, {@code highlight}, {@code rescore}, {@code collapse}, {@code knn}, and {@code neural}
 * with the API's own embedding model. It keeps the same rules: an allowlist on the serialized top-level keys, no
 * lookups, no scripts and no request-level search pipeline. Moving these APIs onto the shared check as it is would
 * reject requests that callers send today.
 */
public final class MLSearchRequestValidator {

    /**
     * Top-level search request fields these APIs accept. Each one either selects, orders or pages the
     * documents the query matches, or controls how those documents are returned. Any other field is
     * rejected.
     */
    static final Set<String> ALLOWED_SEARCH_SOURCE_FIELDS = Set
        .of(
            "query",
            "post_filter",
            "from",
            "size",
            "timeout",
            "terminate_after",
            "min_score",
            "version",
            "seq_no_primary_term",
            "_source",
            "stored_fields",
            "docvalue_fields",
            "fields",
            "sort",
            "track_scores",
            "include_named_queries_score",
            "track_total_hits",
            "search_after",
            "aggregations",
            "highlight",
            "rescore",
            "collapse"
        );

    /**
     * Aggregation types allowed under {@link AggregationPolicy#QUERY_SCOPED}. Each one only reads the
     * documents matched by the query. {@code global}, {@code top_hits}, {@code significant_*},
     * pipeline aggregations and any type not listed here are rejected.
     */
    static final Set<String> QUERY_SCOPED_AGGREGATION_TYPES = Set
        .of(
            "terms",
            "cardinality",
            "value_count",
            "min",
            "max",
            "avg",
            "sum",
            "stats",
            "filter",
            "filters",
            "composite",
            "histogram",
            "date_histogram",
            "range",
            "date_range",
            "missing"
        );

    /**
     * Extra top-level fields accepted under {@link AggregationPolicy#UNFILTERED}. Their output describes how
     * the query matched or scored documents, which only reveals documents the caller can already read in full
     * when the API applies no per-document access filter.
     */
    static final Set<String> UNFILTERED_EXTRA_SEARCH_SOURCE_FIELDS = Set.of("explain", "profile");

    /**
     * Aggregation types allowed under {@link AggregationPolicy#UNFILTERED}, on top of
     * {@link #QUERY_SCOPED_AGGREGATION_TYPES}. They may read documents outside the query, which is safe only
     * when the API applies no per-document access filter.
     */
    static final Set<String> UNFILTERED_EXTRA_AGGREGATION_TYPES = Set
        .of("global", "top_hits", "percentiles", "percentile_ranks", "extended_stats", "median_absolute_deviation");

    /** Pipeline aggregation types allowed under {@link AggregationPolicy#UNFILTERED}. None of them runs a script. */
    static final Set<String> UNFILTERED_PIPELINE_AGGREGATION_TYPES = Set
        .of(
            "avg_bucket",
            "sum_bucket",
            "min_bucket",
            "max_bucket",
            "stats_bucket",
            "extended_stats_bucket",
            "percentiles_bucket",
            "derivative",
            "cumulative_sum",
            "bucket_sort",
            "serial_diff"
        );

    /**
     * {@code function_score} functions these APIs accept. Each one scores a document from its own field values
     * or a constant; {@code script_score} and any function another plugin registers are rejected.
     */
    static final Set<String> ALLOWED_SCORE_FUNCTIONS = Set.of("weight", "random_score", "field_value_factor", "gauss", "linear", "exp");

    /** Query types that run the embedding model named in the query. See {@link #validate(SearchSourceBuilder, AggregationPolicy, String, ActionListener)}. */
    static final Set<String> MODEL_QUERY_TYPES = Set.of("neural", "neural_sparse");

    /** Protected fields for connector search: the encrypted connector credential. */
    public static final List<String> CONNECTOR_PROTECTED_FIELDS = List.of(HttpConnector.CREDENTIAL_FIELD);

    /** Protected fields for model search: the credential of a model's inline connector. */
    public static final List<String> MODEL_PROTECTED_FIELDS = List.of(MLModel.CONNECTOR_FIELD + "." + HttpConnector.CREDENTIAL_FIELD);

    /** How a search API treats caller-supplied aggregations. */
    public enum AggregationPolicy {
        /** Reject any aggregation. */
        REJECT,
        /**
         * Allow only aggregation types that are bounded by the query, without scripts, without
         * {@code min_doc_count: 0} on {@code terms}, and without reading a protected field.
         * Safe only for APIs whose per-document access filter is applied in {@code query()}.
         */
        QUERY_SCOPED,
        /**
         * For an API that applies no per-document access filter, such as task search without multi-tenancy:
         * every document in the index is already visible to the caller. Allows the
         * {@link #QUERY_SCOPED} aggregations plus {@link #UNFILTERED_EXTRA_AGGREGATION_TYPES} and
         * {@link #UNFILTERED_PIPELINE_AGGREGATION_TYPES}, none of which takes a script here, and also accepts {@code explain}
         * and {@code profile}. Query rules are unchanged.
         */
        UNFILTERED
    }

    private MLSearchRequestValidator() {}

    /**
     * Validates a search request and reports a rejection to the listener.
     *
     * @return true if the request is valid; false if it was rejected, in which case
     *         {@code listener.onFailure} has been called
     */
    public static boolean validate(SearchRequest request, AggregationPolicy aggregationPolicy, ActionListener<?> listener) {
        return validate(request, aggregationPolicy, List.of(), listener);
    }

    /**
     * Validates a search request and reports a rejection to the listener.
     *
     * @param protectedFields fields the API hides from {@code _source}; the request must not return them
     *        through fetch, highlight, sort, collapse or aggregation options
     * @return true if the request is valid; false if it was rejected, in which case
     *         {@code listener.onFailure} has been called
     */
    public static boolean validate(
        SearchRequest request,
        AggregationPolicy aggregationPolicy,
        Collection<String> protectedFields,
        ActionListener<?> listener
    ) {
        try {
            validate(request, aggregationPolicy, protectedFields);
            return true;
        } catch (OpenSearchStatusException e) {
            listener.onFailure(e);
            return false;
        }
    }

    /**
     * Validates a search source and reports a rejection to the listener.
     *
     * @return true if the source is valid; false if it was rejected, in which case
     *         {@code listener.onFailure} has been called
     */
    public static boolean validate(SearchSourceBuilder source, AggregationPolicy aggregationPolicy, ActionListener<?> listener) {
        return validate(source, aggregationPolicy, null, listener);
    }

    /**
     * Validates a search source for an API that searches documents embedded with one known model, such as
     * memory search, and reports a rejection to the listener. On top of the usual rules, {@code neural} and
     * {@code neural_sparse} queries are accepted when they name {@code embeddingModelId} and have no inner
     * {@code filter}, so a caller can run the embedding model the API already uses but no other model.
     *
     * @param embeddingModelId the model the searched documents are embedded with; null accepts no model query
     * @return true if the source is valid; false if it was rejected, in which case
     *         {@code listener.onFailure} has been called
     */
    public static boolean validate(
        SearchSourceBuilder source,
        AggregationPolicy aggregationPolicy,
        String embeddingModelId,
        ActionListener<?> listener
    ) {
        try {
            validate(source, aggregationPolicy, List.of(), embeddingModelId);
            return true;
        } catch (OpenSearchStatusException e) {
            listener.onFailure(e);
            return false;
        }
    }

    /**
     * Validates a search request whose query will be rewritten for access control.
     *
     * @param request the caller's search request; a null request or source is accepted
     * @param aggregationPolicy how to treat aggregations
     * @param protectedFields fields the API hides from {@code _source}; the request must not return them
     *        through fetch, highlight, sort, collapse or aggregation options
     * @throws OpenSearchStatusException with {@link RestStatus#BAD_REQUEST} if the request uses a
     *         feature that is not supported by this API or reads a protected field
     */
    public static void validate(SearchRequest request, AggregationPolicy aggregationPolicy, Collection<String> protectedFields) {
        if (request == null) {
            return;
        }
        if (request.pipeline() != null) {
            throw badRequest("search_pipeline");
        }
        if (request.scroll() != null) {
            throw badRequest("scroll");
        }
        validate(request.source(), aggregationPolicy, protectedFields);
    }

    /**
     * Validates a search source whose query will be rewritten for access control.
     *
     * @param source the caller's search source; null is accepted
     * @param aggregationPolicy how to treat aggregations
     * @param protectedFields fields the API hides from {@code _source}; the source must not return them
     *        through fetch, highlight, sort, collapse or aggregation options
     * @throws OpenSearchStatusException with {@link RestStatus#BAD_REQUEST} if the source uses a
     *         feature that is not supported by this API or reads a protected field
     */
    public static void validate(SearchSourceBuilder source, AggregationPolicy aggregationPolicy, Collection<String> protectedFields) {
        validate(source, aggregationPolicy, protectedFields, null);
    }

    private static void validate(
        SearchSourceBuilder source,
        AggregationPolicy aggregationPolicy,
        Collection<String> protectedFields,
        String embeddingModelId
    ) {
        if (source == null) {
            return;
        }
        validateTopLevelFields(source, aggregationPolicy);
        validateQueryFeatures(source, embeddingModelId);
        if (source.sorts() != null) {
            for (SortBuilder<?> sort : source.sorts()) {
                if (sort instanceof FieldSortBuilder fieldSort) {
                    checkField("sort", fieldSort.getFieldName(), protectedFields);
                } else if (!(sort instanceof ScoreSortBuilder)) {
                    throw new OpenSearchStatusException(
                        "[sort] type [" + sort.getWriteableName() + "] is not supported in this search API",
                        RestStatus.BAD_REQUEST
                    );
                }
            }
        }
        validateProtectedFields(source, protectedFields);
        validateAggregations(source.aggregations(), aggregationPolicy, protectedFields);
    }

    /**
     * Rejects any top-level search source field outside {@link #ALLOWED_SEARCH_SOURCE_FIELDS}. The set of
     * fields is read from the source's own XContent form, so a field that a later OpenSearch version
     * adds to the search request is rejected until it is reviewed and added to the allowlist.
     */
    private static void validateTopLevelFields(SearchSourceBuilder source, AggregationPolicy aggregationPolicy) {
        try (XContentBuilder builder = XContentFactory.jsonBuilder()) {
            source.toXContent(builder, ToXContent.EMPTY_PARAMS);
            try (
                XContentParser parser = XContentHelper
                    .createParser(
                        NamedXContentRegistry.EMPTY,
                        DeprecationHandler.IGNORE_DEPRECATIONS,
                        BytesReference.bytes(builder),
                        MediaTypeRegistry.JSON
                    )
            ) {
                if (parser.nextToken() != XContentParser.Token.START_OBJECT) {
                    throw new IOException("expected an object");
                }
                while (parser.nextToken() == XContentParser.Token.FIELD_NAME) {
                    String field = parser.currentName();
                    if (!ALLOWED_SEARCH_SOURCE_FIELDS.contains(field)
                        && !(aggregationPolicy == AggregationPolicy.UNFILTERED && UNFILTERED_EXTRA_SEARCH_SOURCE_FIELDS.contains(field))) {
                        throw badRequest(field);
                    }
                    parser.nextToken();
                    parser.skipChildren();
                }
            }
        } catch (OpenSearchStatusException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // Fail closed: a source that cannot be read back cannot be checked.
            throw new OpenSearchStatusException(
                "Invalid search request: " + Objects.toString(e.getMessage(), e.getClass().getSimpleName()),
                RestStatus.BAD_REQUEST,
                e
            );
        }
    }

    /**
     * Query types, by name, that these APIs accept anywhere a query can appear. None of them fetches another
     * document, runs a script or model, or exposes index-wide statistics beyond normal scoring, with these limits: a {@code terms} query must not use a
     * terms lookup (callers resolve lookups first, see {@code MLSearchLookupResolver}), a
     * {@code function_score} query must not use a {@code script_score} function, and a {@code knn} query must
     * not have an inner {@code filter}. Any other type is rejected, including types from other plugins, so a
     * query type added later is rejected until it has been reviewed.
     */
    static final Set<String> ALLOWED_QUERY_TYPES = Set
        .of(
            "bool",
            "boosting",
            "constant_score",
            "dis_max",
            "nested",
            "match_all",
            "match_none",
            "term",
            "terms",
            "ids",
            "exists",
            "range",
            "prefix",
            "wildcard",
            "regexp",
            "fuzzy",
            "match",
            "match_phrase",
            "match_phrase_prefix",
            "match_bool_prefix",
            "multi_match",
            "query_string",
            "simple_query_string",
            "function_score",
            "knn"
        );

    /**
     * Rejects queries that are not limited to the documents the API's filter selects: any type outside
     * {@link #ALLOWED_QUERY_TYPES}, a {@code terms} query with a terms lookup (it fetches a document from
     * any index), and {@code inner_hits} (a separate fetch with its own options, such as {@code explain}).
     * Every query in the request is walked structurally ({@code query}, {@code post_filter},
     * {@code rescore}, {@code filter} and {@code filters} aggregations, highlight queries and nested sort
     * filters), so these are matched only where they are real query clauses, not where the same names
     * appear as a field value or an aggregation name.
     */
    private static void validateQueryFeatures(SearchSourceBuilder source, String embeddingModelId) {
        QueryBuilderVisitor visitor = queryVisitor(embeddingModelId);
        visitQuery(source.query(), visitor);
        visitQuery(source.postFilter(), visitor);
        if (source.rescores() != null) {
            for (RescorerBuilder<?> rescorer : source.rescores()) {
                if (rescorer instanceof QueryRescorerBuilder queryRescorer) {
                    visitQuery(queryRescorer.getRescoreQuery(), visitor);
                } else {
                    throw new OpenSearchStatusException(
                        "[rescore] type [" + rescorer.getWriteableName() + "] is not supported in this search API",
                        RestStatus.BAD_REQUEST
                    );
                }
            }
        }
        HighlightBuilder highlighter = source.highlighter();
        if (highlighter != null) {
            visitQuery(highlighter.highlightQuery(), visitor);
            for (HighlightBuilder.Field field : highlighter.fields()) {
                visitQuery(field.highlightQuery(), visitor);
            }
        }
        visitSortQueries(source.sorts(), visitor);
        if (source.aggregations() != null) {
            visitAggregationQueries(source.aggregations().getAggregatorFactories(), visitor);
        }
        CollapseBuilder collapse = source.collapse();
        if (collapse != null && collapse.getInnerHits() != null && !collapse.getInnerHits().isEmpty()) {
            throw badRequest("inner_hits");
        }
    }

    /**
     * Validates a caller-supplied query that an ML API combines with its own access filter, such as the
     * {@code filter} of the memory semantic and hybrid search APIs. The same query rules apply as for a
     * query in a search request.
     *
     * @param query the caller's query; null is accepted
     * @throws OpenSearchStatusException with {@link RestStatus#BAD_REQUEST} if the query uses a query type
     *         or feature that is not supported by this API
     */
    public static void validateQuery(QueryBuilder query) {
        visitQuery(query, queryVisitor(null));
    }

    private static QueryBuilderVisitor queryVisitor(String embeddingModelId) {
        // Each query is checked once. Core visit() for boosting and function_score hands children to this
        // visitor again after the explicit walk below, so without this set a chain of such queries would be
        // walked a number of times that grows exponentially with its depth.
        Set<QueryBuilder> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return new QueryBuilderVisitor() {
            @Override
            public void accept(QueryBuilder queryBuilder) {
                if (queryBuilder == null || !visited.add(queryBuilder)) {
                    return;
                }
                String type = queryBuilder.getWriteableName();
                if (MODEL_QUERY_TYPES.contains(type)) {
                    validateModelQuery(queryBuilder, embeddingModelId);
                    return;
                }
                if (!ALLOWED_QUERY_TYPES.contains(type)) {
                    throw badRequest(type);
                }
                if (queryBuilder instanceof TermsQueryBuilder terms && terms.termsLookup() != null) {
                    throw new OpenSearchStatusException(
                        "[terms lookup] is not supported here; list the terms instead. Over the REST API without "
                            + "multi-tenancy, lookups in [query], [post_filter] and memory [filter] are resolved with your own "
                            + "permissions, except in [rescore], aggregations and directly under [boosting] or [function_score]",
                        RestStatus.BAD_REQUEST
                    );
                }
                if ("knn".equals(type) && fieldBody(queryBuilder).containsKey("filter")) {
                    throw new OpenSearchStatusException(
                        "[filter] inside [knn] is not supported in this search API; put the filter in a [bool] clause",
                        RestStatus.BAD_REQUEST
                    );
                }
                if (queryBuilder instanceof NestedQueryBuilder nested && nested.innerHit() != null) {
                    throw badRequest("inner_hits");
                }
                // Walk every compound query's children explicitly instead of relying on core visit(): some
                // versions this fix is backported to only accept() the child of nested, constant_score and
                // dis_max without descending into it, and boosting never descends.
                if (queryBuilder instanceof BoolQueryBuilder bool) {
                    visitQueries(bool.must(), this);
                    visitQueries(bool.filter(), this);
                    visitQueries(bool.should(), this);
                    visitQueries(bool.mustNot(), this);
                } else if (queryBuilder instanceof NestedQueryBuilder nestedQuery) {
                    visitQuery(nestedQuery.query(), this);
                } else if (queryBuilder instanceof ConstantScoreQueryBuilder constantScore) {
                    visitQuery(constantScore.innerQuery(), this);
                } else if (queryBuilder instanceof DisMaxQueryBuilder disMax) {
                    visitQueries(disMax.innerQueries(), this);
                } else if (queryBuilder instanceof BoostingQueryBuilder boosting) {
                    visitQuery(boosting.positiveQuery(), this);
                    visitQuery(boosting.negativeQuery(), this);
                } else if (queryBuilder instanceof FunctionScoreQueryBuilder functionScore) {
                    // Core visit() walks the scored query but not the function filters.
                    visitQuery(functionScore.query(), this);
                    for (FunctionScoreQueryBuilder.FilterFunctionBuilder function : functionScore.filterFunctionBuilders()) {
                        String functionName = function.getScoreFunction().getName();
                        if (!ALLOWED_SCORE_FUNCTIONS.contains(functionName)) {
                            throw badRequest(functionName + " function");
                        }
                        visitQuery(function.getFilter(), this);
                    }
                }
            }

            @Override
            public QueryBuilderVisitor getChildVisitor(BooleanClause.Occur occur) {
                return this;
            }
        };
    }

    /**
     * Accepts a {@code neural} or {@code neural_sparse} query only when it names the model the searched
     * documents are embedded with and has no inner {@code filter}. These query types come from another plugin,
     * so they are read from their XContent form. Each names one field, whose body holds {@code model_id}.
     */
    private static void validateModelQuery(QueryBuilder query, String embeddingModelId) {
        String type = query.getWriteableName();
        if (embeddingModelId == null) {
            throw badRequest(type);
        }
        Map<?, ?> fieldBody = fieldBody(query);
        if (fieldBody.containsKey("filter")) {
            throw new OpenSearchStatusException(
                "[filter] inside [" + type + "] is not supported in this search API; put the filter in a [bool] clause",
                RestStatus.BAD_REQUEST
            );
        }
        if (!embeddingModelId.equals(fieldBody.get("model_id"))) {
            throw new OpenSearchStatusException(
                "[" + type + "] query in this search API must set [model_id] to the embedding model [" + embeddingModelId + "]",
                RestStatus.BAD_REQUEST
            );
        }
    }

    /**
     * Returns the body of a single-field query from another plugin, such as {@code knn} or {@code neural}:
     * the object under the one field the query names.
     */
    private static Map<?, ?> fieldBody(QueryBuilder query) {
        Map<String, Object> body = queryBody(query);
        if (body.size() != 1 || !(body.values().iterator().next() instanceof Map<?, ?> fieldBody)) {
            throw new OpenSearchStatusException(
                "[" + query.getWriteableName() + "] query must name exactly one field",
                RestStatus.BAD_REQUEST
            );
        }
        return fieldBody;
    }

    /** Returns the body of a query's XContent form: the object under the query's own name. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> queryBody(QueryBuilder query) {
        try (XContentBuilder builder = XContentFactory.jsonBuilder()) {
            query.toXContent(builder, ToXContent.EMPTY_PARAMS);
            Map<String, Object> map = XContentHelper.convertToMap(BytesReference.bytes(builder), false, MediaTypeRegistry.JSON).v2();
            Object body = map.get(query.getWriteableName());
            if (!(body instanceof Map)) {
                throw new IOException("expected an object under [" + query.getWriteableName() + "]");
            }
            return (Map<String, Object>) body;
        } catch (IOException | RuntimeException e) {
            // Fail closed: a query that cannot be read back cannot be checked.
            throw new OpenSearchStatusException(
                "Invalid [" + query.getWriteableName() + "] query: " + Objects.toString(e.getMessage(), e.getClass().getSimpleName()),
                RestStatus.BAD_REQUEST,
                e
            );
        }
    }

    @SuppressWarnings("deprecation")
    private static QueryBuilder deprecatedNestedFilter(FieldSortBuilder sort) {
        // nested_filter is deprecated in favour of nested.filter but is still parsed.
        return sort.getNestedFilter();
    }

    private static void visitQueries(List<QueryBuilder> queries, QueryBuilderVisitor visitor) {
        for (QueryBuilder query : queries) {
            visitQuery(query, visitor);
        }
    }

    private static void visitQuery(QueryBuilder query, QueryBuilderVisitor visitor) {
        if (query != null) {
            query.visit(visitor);
        }
    }

    /** Walks the queries a field sort can hold: its nested filter, in both the current and the deprecated form. */
    private static void visitSortQueries(List<SortBuilder<?>> sorts, QueryBuilderVisitor visitor) {
        if (sorts == null) {
            return;
        }
        for (SortBuilder<?> sort : sorts) {
            if (sort instanceof FieldSortBuilder fieldSort) {
                visitQuery(deprecatedNestedFilter(fieldSort), visitor);
                for (NestedSortBuilder nestedSort = fieldSort.getNestedSort(); nestedSort != null; nestedSort = nestedSort
                    .getNestedSort()) {
                    visitQuery(nestedSort.getFilter(), visitor);
                }
            }
        }
    }

    private static void visitAggregationQueries(Collection<AggregationBuilder> aggregations, QueryBuilderVisitor visitor) {
        if (aggregations == null) {
            return;
        }
        for (AggregationBuilder aggregation : aggregations) {
            if (aggregation instanceof TopHitsAggregationBuilder topHits) {
                // top_hits runs its own fetch and sort, so the queries in its sorts are checked like the request's.
                visitSortQueries(topHits.sorts(), visitor);
            }
            if (aggregation instanceof FilterAggregationBuilder filter) {
                visitQuery(filter.getFilter(), visitor);
            } else if (aggregation instanceof FiltersAggregationBuilder filters) {
                for (FiltersAggregator.KeyedFilter keyedFilter : filters.filters()) {
                    visitQuery(keyedFilter.filter(), visitor);
                }
            }
            visitAggregationQueries(aggregation.getSubAggregations(), visitor);
        }
    }

    private static void validateProtectedFields(SearchSourceBuilder source, Collection<String> protectedFields) {
        if (protectedFields.isEmpty()) {
            return;
        }
        checkFieldAndFormats("fields", source.fetchFields(), protectedFields);
        checkFieldAndFormats("docvalue_fields", source.docValueFields(), protectedFields);
        StoredFieldsContext storedFields = source.storedFields();
        if (storedFields != null && storedFields.fieldNames() != null) {
            for (String field : storedFields.fieldNames()) {
                checkField("stored_fields", field, protectedFields);
            }
        }
        HighlightBuilder highlighter = source.highlighter();
        if (highlighter != null) {
            for (HighlightBuilder.Field field : highlighter.fields()) {
                checkField("highlight", field.name(), protectedFields);
            }
        }
        CollapseBuilder collapse = source.collapse();
        if (collapse != null) {
            checkField("collapse", collapse.getField(), protectedFields);
        }
    }

    private static void checkFieldAndFormats(String feature, List<FieldAndFormat> fields, Collection<String> protectedFields) {
        if (fields == null) {
            return;
        }
        for (FieldAndFormat field : fields) {
            checkField(feature, field.field, protectedFields);
        }
    }

    private static void checkField(String feature, String field, Collection<String> protectedFields) {
        if (matchesProtectedField(field, protectedFields)) {
            throw new OpenSearchStatusException(
                "[" + feature + "] cannot read field [" + field + "] in this search API",
                RestStatus.BAD_REQUEST
            );
        }
    }

    /**
     * Returns true if a field name or {@code *} pattern could name a protected field or one of its
     * sub-fields. A pattern matches if the text before its first {@code *} is compatible with a
     * protected field, which errs on the side of rejecting.
     */
    static boolean matchesProtectedField(String field, Collection<String> protectedFields) {
        if (field == null) {
            return false;
        }
        String name = field.toLowerCase(Locale.ROOT);
        int wildcard = name.indexOf('*');
        for (String protectedField : protectedFields) {
            String prefix = protectedField.toLowerCase(Locale.ROOT);
            if (wildcard < 0) {
                if (name.equals(prefix) || name.startsWith(prefix + ".")) {
                    return true;
                }
            } else {
                String literal = name.substring(0, wildcard);
                if (prefix.startsWith(literal) || literal.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void validateAggregations(
        AggregatorFactories.Builder aggregations,
        AggregationPolicy aggregationPolicy,
        Collection<String> protectedFields
    ) {
        if (aggregations == null || aggregations.count() == 0) {
            return;
        }
        if (aggregationPolicy == AggregationPolicy.REJECT) {
            throw badRequest("aggs");
        }
        boolean unfiltered = aggregationPolicy == AggregationPolicy.UNFILTERED;
        validatePipelineAggregations(aggregations.getPipelineAggregatorFactories(), unfiltered);
        validateAggregationTree(aggregations.getAggregatorFactories(), unfiltered, protectedFields);
    }

    private static void validatePipelineAggregations(Collection<PipelineAggregationBuilder> pipelines, boolean unfiltered) {
        for (PipelineAggregationBuilder pipeline : pipelines) {
            if (!unfiltered || !UNFILTERED_PIPELINE_AGGREGATION_TYPES.contains(pipeline.getType())) {
                throw badAggregation("pipeline aggregations are not supported");
            }
        }
    }

    private static void validateAggregationTree(
        Collection<AggregationBuilder> aggregations,
        boolean unfiltered,
        Collection<String> protectedFields
    ) {
        for (AggregationBuilder aggregation : aggregations) {
            String type = aggregation.getType();
            if (!QUERY_SCOPED_AGGREGATION_TYPES.contains(type) && !(unfiltered && UNFILTERED_EXTRA_AGGREGATION_TYPES.contains(type))) {
                throw badAggregation("aggregation type [" + type + "] is not supported");
            }
            if (!unfiltered && aggregation instanceof TermsAggregationBuilder terms && terms.minDocCount() < 1) {
                throw badAggregation("[terms] aggregation requires min_doc_count >= 1");
            }
            if (aggregation instanceof TopHitsAggregationBuilder topHits) {
                validateTopHits(topHits, protectedFields);
            }
            if (aggregation instanceof ValuesSourceAggregationBuilder<?> valuesSource) {
                validateValuesSource(type, valuesSource.field(), valuesSource.script() != null, protectedFields);
            }
            if (aggregation instanceof CompositeAggregationBuilder composite) {
                for (CompositeValuesSourceBuilder<?> source : composite.sources()) {
                    validateValuesSource(type, source.field(), source.script() != null, protectedFields);
                }
            }
            validatePipelineAggregations(aggregation.getPipelineAggregations(), unfiltered);
            validateAggregationTree(aggregation.getSubAggregations(), unfiltered, protectedFields);
        }
    }

    /**
     * A {@code top_hits} aggregation runs its own fetch, so it gets the request's script, sort and highlight limits.
     * Queries in its sorts are checked by {@link #validateQueryFeatures}. Its fetch does not apply the {@code _source}
     * exclusions the API sets on the request, so it is rejected on an API that hides fields.
     */
    private static void validateTopHits(TopHitsAggregationBuilder topHits, Collection<String> protectedFields) {
        if (topHits.scriptFields() != null && !topHits.scriptFields().isEmpty()) {
            throw badAggregation("scripts are not supported in [top_hits] aggregation");
        }
        if (topHits.sorts() != null) {
            for (SortBuilder<?> sort : topHits.sorts()) {
                if (!(sort instanceof FieldSortBuilder) && !(sort instanceof ScoreSortBuilder)) {
                    throw badAggregation("[top_hits] supports only field and score sorts");
                }
            }
        }
        if (topHits.highlighter() != null) {
            throw badAggregation("[highlight] is not supported in [top_hits] aggregation");
        }
        if (topHits.explain()) {
            throw badAggregation("[explain] is not supported in [top_hits] aggregation");
        }
        if (!protectedFields.isEmpty()) {
            throw badAggregation("[top_hits] aggregation is not supported on this API");
        }
    }

    private static void validateValuesSource(String type, String field, boolean hasScript, Collection<String> protectedFields) {
        if (hasScript) {
            throw badAggregation("scripts are not supported in [" + type + "] aggregation");
        }
        if (matchesProtectedField(field, protectedFields)) {
            throw badAggregation("field [" + field + "] cannot be aggregated");
        }
    }

    private static OpenSearchStatusException badRequest(String feature) {
        return new OpenSearchStatusException("[" + feature + "] is not supported in this search API", RestStatus.BAD_REQUEST);
    }

    private static OpenSearchStatusException badAggregation(String reason) {
        return new OpenSearchStatusException("Unsupported aggregation in this search API: " + reason, RestStatus.BAD_REQUEST);
    }
}
