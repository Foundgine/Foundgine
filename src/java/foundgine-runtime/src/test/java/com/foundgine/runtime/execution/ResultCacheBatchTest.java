package com.foundgine.runtime.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.ExecutionResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

/** Mirrors the C# {@code ResultCacheBatchTests}. */
class ResultCacheBatchTest {
    private static final ExecutionResult ROWS = new ExecutionResult(List.of());
    private static final Duration TTL = Duration.ofMinutes(5);

    @Test void synchronousCacheIsReadKeyByKeyWithTheGenerationObservedBeforeTheReads() {
        var cache = new MemoryResultCache();
        long generation = cache.generation();
        assertTrue(cache.trySetResult("a", ROWS, TTL, generation));
        assertTrue(cache.trySetResult("c", ROWS, TTL, generation));

        var lookup = ResultCacheBatch.lookupBatchAsync(cache, List.of("a", "b", "c")).join();

        assertEquals(generation, lookup.generation());
        assertEquals(3, lookup.results().size());
        assertNotNull(lookup.results().get(0));
        assertNull(lookup.results().get(1));
        assertNotNull(lookup.results().get(2));
    }

    @Test void synchronousStoreCountsOnlyAcceptedEntries() {
        var cache = new MemoryResultCache();
        long stale = cache.generation();
        cache.invalidateAll();

        int rejected = ResultCacheBatch.storeBatchAsync(cache,
                List.of(new ResultCacheEntry("a", ROWS), new ResultCacheEntry("b", ROWS)), TTL, stale).join();
        assertEquals(0, rejected);
        assertNull(cache.tryGetResult("a"));

        int stored = ResultCacheBatch.storeBatchAsync(cache,
                List.of(new ResultCacheEntry("a", ROWS), new ResultCacheEntry("b", ROWS)), TTL, cache.generation()).join();
        assertEquals(2, stored);
        assertNotNull(cache.tryGetResult("b"));
    }

    @Test void anAsyncCacheIsCalledOnceForTheWholeBatch() {
        var cache = new CountingAsyncCache();
        long generation = cache.generation();

        int stored = ResultCacheBatch.storeBatchAsync(cache,
                List.of(new ResultCacheEntry("a", ROWS), new ResultCacheEntry("b", ROWS)), TTL, generation).join();
        var lookup = ResultCacheBatch.lookupBatchAsync(cache, List.of("a", "b", "zzz")).join();

        assertEquals(2, stored);
        assertEquals(1, cache.storeCalls);
        assertEquals(1, cache.lookupCalls);
        assertEquals(0, cache.singleReads);
        assertNotNull(lookup.results().get(0));
        assertNull(lookup.results().get(2));
    }

    @Test void aFailingCacheFailsTheFutureInsteadOfThrowingFromTheCall() {
        var broken = new PropagatingResultCacheTest.FlakyCache();
        broken.throwOnAccess = true;

        CompletableFuture<ResultCacheLookup> lookup = ResultCacheBatch.lookupBatchAsync(broken, List.of("a"));
        CompletableFuture<Integer> store = ResultCacheBatch.storeBatchAsync(broken,
                List.of(new ResultCacheEntry("a", ROWS)), TTL, 0);

        assertTrue(lookup.isCompletedExceptionally());
        assertTrue(store.isCompletedExceptionally());
        var thrown = assertThrows(CompletionException.class, lookup::join);
        assertInstanceOf(IllegalStateException.class, thrown.getCause());
    }

    @Test void lookupSlotsMayBeNullAndTheListIsReadOnly() {
        var misses = new ArrayList<IResultCache.CachedResult>();
        misses.add(null);
        var lookup = new ResultCacheLookup(7, misses);
        assertNull(lookup.results().get(0));
        assertThrows(UnsupportedOperationException.class, () -> lookup.results().add(null));
    }

    static final class CountingAsyncCache implements IAsyncResultCache {
        final MemoryResultCache inner = new MemoryResultCache();
        int lookupCalls, storeCalls, singleReads;

        @Override public CompletableFuture<ResultCacheLookup> lookupAsync(List<String> keys) {
            lookupCalls++;
            long generation = inner.generation();
            var results = new ArrayList<IResultCache.CachedResult>();
            for (String key : keys) results.add(inner.tryGetResult(key));
            return CompletableFuture.completedFuture(new ResultCacheLookup(generation, results));
        }

        @Override public CompletableFuture<Integer> storeAsync(List<ResultCacheEntry> entries, Duration ttl, long observedGeneration) {
            storeCalls++;
            int stored = 0;
            for (var entry : entries) if (inner.trySetResult(entry.key(), entry.result(), ttl, observedGeneration)) stored++;
            return CompletableFuture.completedFuture(stored);
        }

        @Override public long generation() { return inner.generation(); }
        @Override public CachedResult tryGetResult(String key) { singleReads++; return inner.tryGetResult(key); }
        @Override public boolean trySetResult(String key, ExecutionResult r, Duration ttl, long g) { return inner.trySetResult(key, r, ttl, g); }
        @Override public ResultHandle tryGetHandle(String token) { return inner.tryGetHandle(token); }
        @Override public void setHandle(String token, ResultHandle handle, Duration ttl) { inner.setHandle(token, handle, ttl); }
        @Override public void invalidateAll() { inner.invalidateAll(); }
    }
}
