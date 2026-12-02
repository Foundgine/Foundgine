package com.foundgine.runtime.execution;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** One speculative read in flight, started by {@link ResultCachePrefetcher#tryBegin}. */
public final class ResultCachePrefetch {
    /** The lookup used for the authorized keys and whether it was the speculative read ({@code reused}). */
    public record Resolved(ResultCacheLookup lookup, boolean reused) { }

    private final IResultCache cache;
    private final String[] keys;
    private final CompletableFuture<ResultCacheLookup> lookup;

    ResultCachePrefetch(IResultCache cache, String[] keys) {
        this.cache = cache;
        this.keys = keys;
        this.lookup = ResultCacheBatch.lookupBatchAsync(cache, List.of(keys));
        // The request may be rejected before anyone waits for this read; its failure must still be observed.
        this.lookup.exceptionally(t -> null);
    }

    /**
     * The lookup for {@code authorizedKeys}: the speculative one when it asked the same cache for exactly those keys
     * ({@code reused} true), otherwise a fresh one. {@code prefetch} may be {@code null}.
     */
    public static CompletableFuture<Resolved> resolve(ResultCachePrefetch prefetch, IResultCache cache,
            List<String> authorizedKeys) {
        if (cache == null) throw new IllegalArgumentException("cache is required");
        if (authorizedKeys == null) throw new IllegalArgumentException("authorizedKeys is required");
        if (prefetch != null && prefetch.cache == cache && sameKeys(prefetch.keys, authorizedKeys))
            return prefetch.lookup.thenApply(l -> new Resolved(l, true));
        return ResultCacheBatch.lookupBatchAsync(cache, authorizedKeys).thenApply(l -> new Resolved(l, false));
    }

    static boolean sameKeys(String[] left, List<String> right) {
        if (left.length != right.size()) return false;
        for (int i = 0; i < left.length; i++)
            if (!left[i].equals(right.get(i))) return false;
        return true;
    }
}
