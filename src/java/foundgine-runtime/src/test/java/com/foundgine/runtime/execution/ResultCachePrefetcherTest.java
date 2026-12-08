package com.foundgine.runtime.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.ExecutionResult;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

/** Mirrors the C# {@code ResultCachePrefetcherTests}. */
class ResultCachePrefetcherTest {
    private static final ExecutionResult ROWS = new ExecutionResult(List.of());

    @Test void nothingIsPrefetchedForADocumentNoAuthorizedCallerHasUsed() {
        var cache = new MemoryResultCache();
        assertNull(new ResultCachePrefetcher().tryBegin(cache, "query { a }"));
    }

    @Test void theSpeculativeReadIsReusedOnlyWhenTheAuthorizedKeysAreExactlyTheRememberedOnes() {
        var cache = new ReadCountingCache();
        long generation = cache.generation();
        cache.trySetResult("k1", ROWS, Duration.ofMinutes(1), generation);
        var prefetcher = new ResultCachePrefetcher();
        prefetcher.remember("doc", List.of("k1", "k2"));

        var prefetch = prefetcher.tryBegin(cache, "doc");
        assertNotNull(prefetch);
        int speculativeReads = cache.reads;
        assertEquals(2, speculativeReads);

        var same = ResultCachePrefetch.resolve(prefetch, cache, List.of("k1", "k2")).join();
        assertTrue(same.reused());
        assertNotNull(same.lookup().results().get(0));
        assertNull(same.lookup().results().get(1));
        assertEquals(speculativeReads, cache.reads); // no second read

        var reordered = ResultCachePrefetch.resolve(prefetch, cache, List.of("k2", "k1")).join();
        assertFalse(reordered.reused());
        var narrower = ResultCachePrefetch.resolve(prefetch, cache, List.of("k1")).join();
        assertFalse(narrower.reused());
        assertNotNull(narrower.lookup().results().get(0));
    }

    @Test void aPrefetchIsNeverReusedForADifferentCacheInstance() {
        var first = new MemoryResultCache();
        var second = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher();
        prefetcher.remember("doc", List.of("k1"));

        var prefetch = prefetcher.tryBegin(first, "doc");
        assertFalse(ResultCachePrefetch.resolve(prefetch, second, List.of("k1")).join().reused());
    }

    @Test void resolveWithoutAPrefetchDoesAnOrdinaryBatchedLookup() {
        var cache = new MemoryResultCache();
        var resolved = ResultCachePrefetch.resolve(null, cache, List.of("k1")).join();
        assertFalse(resolved.reused());
        assertEquals(1, resolved.lookup().results().size());
    }

    @Test void aFailedSpeculativeReadIsObservedAndNeverEscapesUnlessItIsUsed() {
        var broken = new PropagatingResultCacheTest.FlakyCache();
        var healthy = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher();
        prefetcher.remember("doc", List.of("k1"));

        broken.throwOnAccess = true;
        var prefetch = prefetcher.tryBegin(broken, "doc"); // must not throw
        assertNotNull(prefetch);

        assertFalse(ResultCachePrefetch.resolve(prefetch, healthy, List.of("k1")).join().reused());
        assertThrows(CompletionException.class, () -> ResultCachePrefetch.resolve(prefetch, broken, List.of("k1")).join());
    }

    @Test void rememberedKeysAreBoundedAndTheOldestDocumentIsForgottenFirst() {
        var cache = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher(4);
        prefetcher.remember("doc1", List.of("a", "b"));
        prefetcher.remember("doc2", List.of("c", "d"));
        prefetcher.remember("doc3", List.of("e", "f"));

        assertNull(prefetcher.tryBegin(cache, "doc1"));
        assertNotNull(prefetcher.tryBegin(cache, "doc2"));
        assertNotNull(prefetcher.tryBegin(cache, "doc3"));
    }

    @Test void emptyOrOversizedKeySetsAreNotRemembered() {
        var cache = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher(3);
        prefetcher.remember("empty", List.of());
        prefetcher.remember("huge", List.of("a", "b", "c", "d"));
        assertNull(prefetcher.tryBegin(cache, "empty"));
        assertNull(prefetcher.tryBegin(cache, "huge"));
    }

    @Test void aChangedKeySetReplacesTheHintAndKeepsTheAccountingExact() {
        var cache = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher(4);
        prefetcher.remember("doc1", List.of("a", "b"));
        prefetcher.remember("doc1", List.of("a")); // shrinks: only 1 key is now counted
        prefetcher.remember("doc2", List.of("c", "d", "e")); // 1 + 3 = 4, nothing evicted

        assertNotNull(prefetcher.tryBegin(cache, "doc1"));
        assertNotNull(prefetcher.tryBegin(cache, "doc2"));
        assertTrue(ResultCachePrefetch.resolve(prefetcher.tryBegin(cache, "doc1"), cache, List.of("a")).join().reused());
    }

    @Test void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ResultCachePrefetcher(0));
        assertThrows(IllegalArgumentException.class, () -> new ResultCachePrefetcher().tryBegin(null, "doc"));
        assertThrows(IllegalArgumentException.class, () -> new ResultCachePrefetcher().remember(null, List.of("a")));
    }

    static final class ReadCountingCache implements IResultCache {
        private final MemoryResultCache inner = new MemoryResultCache();
        int reads;
        @Override public long generation() { return inner.generation(); }
        @Override public CachedResult tryGetResult(String key) { reads++; return inner.tryGetResult(key); }
        @Override public boolean trySetResult(String key, ExecutionResult r, Duration ttl, long g) { return inner.trySetResult(key, r, ttl, g); }
        @Override public ResultHandle tryGetHandle(String token) { return inner.tryGetHandle(token); }
        @Override public void setHandle(String token, ResultHandle handle, Duration ttl) { inner.setHandle(token, handle, ttl); }
        @Override public void invalidateAll() { inner.invalidateAll(); }
    }
}
