package com.foundgine.runtime.execution;

import com.foundgine.runtime.execution.IResultCache.CachedResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Batched lookups and stores over any {@link IResultCache}. Caches that implement {@link IAsyncResultCache} get one
 * network round trip; every other cache is read and written key by key on the calling thread.
 * Equivalent of the C# {@code ResultCacheBatchExtensions}.
 */
public final class ResultCacheBatch {
    private ResultCacheBatch() { }

    public static CompletableFuture<ResultCacheLookup> lookupBatchAsync(IResultCache cache, List<String> keys) {
        if (cache == null) throw new IllegalArgumentException("cache is required");
        if (keys == null) throw new IllegalArgumentException("keys is required");
        if (cache instanceof IAsyncResultCache asynchronous) {
            try { return asynchronous.lookupAsync(keys); }
            catch (RuntimeException e) { return CompletableFuture.failedFuture(e); }
        }
        try { return CompletableFuture.completedFuture(lookupSynchronously(cache, keys)); }
        catch (RuntimeException e) { return CompletableFuture.failedFuture(e); }
    }

    public static CompletableFuture<Integer> storeBatchAsync(IResultCache cache, List<ResultCacheEntry> entries,
            Duration ttl, long observedGeneration) {
        if (cache == null) throw new IllegalArgumentException("cache is required");
        if (entries == null) throw new IllegalArgumentException("entries is required");
        if (cache instanceof IAsyncResultCache asynchronous) {
            try { return asynchronous.storeAsync(entries, ttl, observedGeneration); }
            catch (RuntimeException e) { return CompletableFuture.failedFuture(e); }
        }
        try {
            int stored = 0;
            for (ResultCacheEntry entry : entries)
                if (cache.trySetResult(entry.key(), entry.result(), ttl, observedGeneration)) stored++;
            return CompletableFuture.completedFuture(stored);
        } catch (RuntimeException e) { return CompletableFuture.failedFuture(e); }
    }

    private static ResultCacheLookup lookupSynchronously(IResultCache cache, List<String> keys) {
        long generation = cache.generation(); // before the reads: an invalidation in between rejects the later store
        List<CachedResult> results = new ArrayList<>(keys.size());
        for (String key : keys) results.add(cache.tryGetResult(key));
        return new ResultCacheLookup(generation, results);
    }
}
