/*
 * Copyright OpenSearch Contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.opensearch.ml.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.opensearch.action.support.ContextPreservingActionListener;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.index.query.BaseQueryRewriteContext;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.BoostingQueryBuilder;
import org.opensearch.index.query.ConstantScoreQueryBuilder;
import org.opensearch.index.query.DisMaxQueryBuilder;
import org.opensearch.index.query.NestedQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.Rewriteable;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.index.query.functionscore.FunctionScoreQueryBuilder;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.transport.client.Client;

/**
 * Resolves {@code terms} lookups in a caller's ML search request with the caller's own permissions.
 *
 * <p>The ML search APIs run the search with the plugin's privileges. A {@code terms} lookup left in the
 * query would then fetch its document with those privileges, from any index. This class fetches each
 * lookup document first, under the caller's security context, and replaces the lookup with the terms it
 * returned. A caller who cannot read the document (or, for a lookup by query, search its index) gets the
 * same error as from that read, and document- and field-level security apply as for any read.
 *
 * <p>Call it from the REST handler, where the thread context is the caller's, before the transport action
 * runs. Lookups are resolved in {@code query}, {@code post_filter} and standalone caller queries (the memory
 * {@code filter}, delete by query): at the top level, in any {@code bool} or {@code dis_max} clause list, and
 * under {@code constant_score} and {@code nested} (copied with the resolved child), except directly under
 * {@code boosting} or {@code function_score}. A lookup anywhere else, including in {@code rescore} or an
 * aggregation filter, is left in place, and {@code MLSearchRequestValidator} rejects it.
 *
 * <p>With multi-tenancy on, lookups are not resolved: the caller's index permissions do not separate tenants
 * that share an index, so the validator rejects the lookup instead.
 */
public final class MLSearchLookupResolver {

    private MLSearchLookupResolver() {}

    /**
     * Resolves the lookups in {@code source.query()} and {@code source.postFilter()} in place.
     *
     * @param multiTenancyEnabled when true, nothing is resolved and the listener completes at once
     */
    public static void resolve(
        Client client,
        NamedXContentRegistry registry,
        boolean multiTenancyEnabled,
        SearchSourceBuilder source,
        ActionListener<Void> listener
    ) {
        if (source == null || multiTenancyEnabled) {
            listener.onResponse(null);
            return;
        }
        List<Slot> slots = new ArrayList<>();
        collect(source.query(), source::query, slots);
        collect(source.postFilter(), source::postFilter, slots);
        resolveSlots(client, registry, slots, listener);
    }

    /**
     * Resolves the lookups in a standalone caller query and returns the resolved query.
     *
     * @param multiTenancyEnabled when true, nothing is resolved and the query is returned unchanged
     */
    public static void resolve(
        Client client,
        NamedXContentRegistry registry,
        boolean multiTenancyEnabled,
        QueryBuilder query,
        ActionListener<QueryBuilder> listener
    ) {
        if (multiTenancyEnabled) {
            listener.onResponse(query);
            return;
        }
        QueryBuilder[] result = { query };
        List<Slot> slots = new ArrayList<>();
        collect(query, q -> result[0] = q, slots);
        resolveSlots(client, registry, slots, ActionListener.wrap(v -> listener.onResponse(result[0]), listener::onFailure));
    }

    private record Slot(TermsQueryBuilder lookup, Consumer<QueryBuilder> replace) {
    }

    /**
     * Collects lookups that can be replaced in place. {@code replace} is null where the parent query cannot
     * take a new child; a lookup there is not collected.
     */
    private static void collect(QueryBuilder query, Consumer<QueryBuilder> replace, List<Slot> slots) {
        if (query == null) {
            return;
        }
        if (query instanceof TermsQueryBuilder terms && terms.termsLookup() != null) {
            if (replace != null) {
                slots.add(new Slot(terms, replace));
            }
        } else if (query instanceof BoolQueryBuilder bool) {
            collectList(bool.must(), slots);
            collectList(bool.filter(), slots);
            collectList(bool.should(), slots);
            collectList(bool.mustNot(), slots);
        } else if (query instanceof DisMaxQueryBuilder disMax) {
            collectList(disMax.innerQueries(), slots);
        } else if (query instanceof ConstantScoreQueryBuilder constantScore) {
            // The child is final, so a resolved child replaces the whole constant_score with a copy.
            collect(
                constantScore.innerQuery(),
                replace == null
                    ? null
                    : q -> replace
                        .accept(new ConstantScoreQueryBuilder(q).boost(constantScore.boost()).queryName(constantScore.queryName())),
                slots
            );
        } else if (query instanceof NestedQueryBuilder nested) {
            // Copy only when the copy is exact; the validator rejects inner_hits anyway.
            collect(
                nested.query(),
                replace == null || nested.innerHit() != null
                    ? null
                    : q -> replace
                        .accept(
                            new NestedQueryBuilder(nested.path(), q, nested.scoreMode())
                                .ignoreUnmapped(nested.ignoreUnmapped())
                                .boost(nested.boost())
                                .queryName(nested.queryName())
                        ),
                slots
            );
        } else if (query instanceof BoostingQueryBuilder boosting) {
            collect(boosting.positiveQuery(), null, slots);
            collect(boosting.negativeQuery(), null, slots);
        } else if (query instanceof FunctionScoreQueryBuilder functionScore) {
            collect(functionScore.query(), null, slots);
        }
    }

    private static void collectList(List<QueryBuilder> clauses, List<Slot> slots) {
        for (int i = 0; i < clauses.size(); i++) {
            int index = i;
            collect(clauses.get(i), q -> clauses.set(index, q), slots);
        }
    }

    private static void resolveSlots(Client client, NamedXContentRegistry registry, List<Slot> slots, ActionListener<Void> listener) {
        if (slots.isEmpty()) {
            listener.onResponse(null);
            return;
        }
        ThreadContext threadContext = client.threadPool().getThreadContext();
        ActionListener<Void> done = new ContextPreservingActionListener<>(threadContext.newRestorableContext(false), listener);
        AtomicInteger remaining = new AtomicInteger(slots.size());
        AtomicBoolean failed = new AtomicBoolean(false);
        for (Slot slot : slots) {
            // The context carries only the client: rewriting a terms query needs nothing else, and its
            // lookup fetch is the only async action it registers.
            BaseQueryRewriteContext context = new BaseQueryRewriteContext(registry, null, client, System::currentTimeMillis);
            Rewriteable.rewriteAndFetch((QueryBuilder) slot.lookup(), context, ActionListener.wrap(resolved -> {
                synchronized (slots) {
                    slot.replace().accept(resolved);
                }
                if (remaining.decrementAndGet() == 0 && !failed.get()) {
                    done.onResponse(null);
                }
            }, e -> {
                if (failed.compareAndSet(false, true)) {
                    done.onFailure(e);
                }
            }));
        }
    }
}
