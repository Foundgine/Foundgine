package com.foundgine.runtime.execution;

import static org.junit.jupiter.api.Assertions.*;
import com.foundgine.core.execution.ExecutionResult;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemoryResultCacheTests {
    @Test void cacheIsBoundedAndReturnsStoredResult() {
        var cache = new MemoryResultCache(1);
        var first = new ExecutionResult(List.of());
        var second = new ExecutionResult(List.of());
        long generation = cache.generation();
        assertTrue(cache.trySetResult("a", first, Duration.ofSeconds(30), generation));
        assertSame(first, cache.tryGetResult("a").result());
        assertTrue(cache.trySetResult("b", second, Duration.ofSeconds(30), generation));
        assertNull(cache.tryGetResult("a"));
        assertSame(second, cache.tryGetResult("b").result());
    }

    @Test void invalidationClearsRowsAndRejectsInFlightPopulation() {
        var cache = new MemoryResultCache();
        long observed = cache.generation();
        cache.invalidateAll();
        assertFalse(cache.trySetResult("stale", new ExecutionResult(List.of()), Duration.ofSeconds(30), observed));
        assertNull(cache.tryGetResult("stale"));
    }

    @Test void expiredEntriesAreNotReturned() throws InterruptedException {
        var cache = new MemoryResultCache();
        cache.trySetResult("short", new ExecutionResult(List.of()), Duration.ofMillis(1), cache.generation());
        Thread.sleep(10);
        assertNull(cache.tryGetResult("short"));
    }
}
