package com.foundgine.runtime.execution;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Optional surface for caches that live across a network: one non-blocking round trip for any number of keys.
 * Equivalent of the C# {@code IAsyncResultCache}. Methods report failure through the returned future and never throw
 * synchronously.
 */
public interface IAsyncResultCache extends IResultCache {
    CompletableFuture<ResultCacheLookup> lookupAsync(List<String> keys);

    /** Stores the entries only while {@code observedGeneration} is current. Completes with how many were stored. */
    CompletableFuture<Integer> storeAsync(List<ResultCacheEntry> entries, Duration ttl, long observedGeneration);
}
