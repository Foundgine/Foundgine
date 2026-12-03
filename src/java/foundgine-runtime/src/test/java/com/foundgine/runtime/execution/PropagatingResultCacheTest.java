package com.foundgine.runtime.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.execution.ExecutionResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PropagatingResultCacheTest {
    private static final String NS = "orders-prod";
    private static final ExecutionResult ROWS = new ExecutionResult(List.of());
    private static final Duration TTL = Duration.ofMinutes(5);

    @Test void invalidateAllInvalidatesInnerAndPublishesOneEvent() {
        var inner = new FlakyCache();
        var publisher = new CapturingPublisher();
        var cache = new PropagatingResultCache(inner, publisher, NS, "pod-1", Duration.ofSeconds(1), 16, null, null);
        cache.invalidateAll();
        assertEquals(1, inner.invalidateCalls);
        assertEquals(1, publisher.published.size());
        assertEquals("pod-1", publisher.published.get(0).originReplicaId());
        assertTrue(publisher.published.get(0).originApplied());
    }

    @Test void publisherFailureNeverEscapesAndDoesNotMakeTheCacheSuspect() {
        var failures = new ArrayList<String>();
        var publisher = new CapturingPublisher();
        publisher.fail = true;
        var cache = new PropagatingResultCache(new FlakyCache(), publisher, NS, null, Duration.ofSeconds(1), 16,
                (op, e) -> failures.add(op), null);
        cache.invalidateAll();
        assertFalse(cache.isSuspect());
        assertEquals(List.of("publish"), failures);
    }

    @Test void failedInnerInvalidationServesNoRowsAndHealsWhenTheBackendReturns() {
        var inner = new FlakyCache();
        var publisher = new CapturingPublisher();
        var cache = new PropagatingResultCache(inner, publisher, NS, "pod-1", Duration.ZERO, 16, null, null);
        long generation = cache.generation();
        assertTrue(cache.trySetResult("q", ROWS, TTL, generation));

        inner.down = true;
        cache.invalidateAll(); // must not throw
        assertTrue(cache.isSuspect());
        assertFalse(publisher.published.get(0).originApplied());
        assertNull(cache.tryGetResult("q"));
        assertEquals(-1, cache.generation());
        assertFalse(cache.trySetResult("q2", ROWS, TTL, generation));

        inner.down = false;
        assertNull(cache.tryGetResult("q")); // heal invalidated the old row: miss, never stale data
        assertFalse(cache.isSuspect());
        assertTrue(cache.trySetResult("q3", ROWS, TTL, cache.generation()));
        assertNotNull(cache.tryGetResult("q3"));
    }

    @Test void healAttemptsArePaced() {
        var inner = new FlakyCache();
        var now = new AtomicLong(0);
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-1", Duration.ofSeconds(1), 16,
                null, now::get);
        inner.down = true;
        cache.invalidateAll();
        int attempts = inner.invalidateAttempts;
        for (int i = 0; i < 20; i++) assertNull(cache.tryGetResult("q"));
        assertEquals(attempts, inner.invalidateAttempts);
        now.addAndGet(Duration.ofSeconds(2).toNanos());
        assertNull(cache.tryGetResult("q"));
        assertEquals(attempts + 1, inner.invalidateAttempts);
    }

    @Test void backendErrorsDegradeToAMissNeverAHit() {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS);
        long generation = cache.generation();
        assertTrue(cache.trySetResult("q", ROWS, TTL, generation));
        inner.throwOnAccess = true;
        assertNull(cache.tryGetResult("q"));
        assertFalse(cache.trySetResult("q", ROWS, TTL, generation));
        assertEquals(-1, cache.generation());
        assertNull(cache.tryGetHandle("h"));
        cache.setHandle("h", new IResultCache.ResultHandle(null, "p", Instant.now().plusSeconds(60)), TTL); // no throw
    }

    @Test void applyRemoteIsIdempotentByEventId() {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-2", Duration.ofSeconds(1), 16, null, null);
        var event = new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now());
        assertEquals(ResultCacheInvalidationOutcome.APPLIED, cache.applyRemote(event));
        assertEquals(ResultCacheInvalidationOutcome.DUPLICATE, cache.applyRemote(event));
        assertEquals(1, inner.invalidateCalls);
    }

    @Test void applyRemoteIgnoresOtherNamespacesAndOwnAppliedEventsButAppliesOwnFailedOnes() {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-1", Duration.ofSeconds(1), 16, null, null);
        assertEquals(ResultCacheInvalidationOutcome.IGNORED_NAMESPACE,
                cache.applyRemote(new ResultCacheInvalidation(UUID.randomUUID(), "other", "pod-9", true, Instant.now())));
        assertEquals(ResultCacheInvalidationOutcome.IGNORED_OWN_ORIGIN,
                cache.applyRemote(new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now())));
        assertEquals(0, inner.invalidateCalls);
        assertEquals(ResultCacheInvalidationOutcome.APPLIED,
                cache.applyRemote(new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", false, Instant.now())));
        assertEquals(1, inner.invalidateCalls);
    }

    @Test void applyRemoteFailureThrowsIsRetriedAndOnlyThenRemembered() {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-2", Duration.ofSeconds(1), 16, null, null);
        var event = new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now());
        inner.down = true;
        assertThrows(RuntimeException.class, () -> cache.applyRemote(event));
        inner.down = false;
        assertEquals(ResultCacheInvalidationOutcome.APPLIED, cache.applyRemote(event));
        assertEquals(ResultCacheInvalidationOutcome.DUPLICATE, cache.applyRemote(event));
    }

    @Test void dedupeMemoryIsBounded() {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-2", Duration.ofSeconds(1), 2, null, null);
        var first = new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now());
        cache.applyRemote(first);
        cache.applyRemote(new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now()));
        cache.applyRemote(new ResultCacheInvalidation(UUID.randomUUID(), NS, "pod-1", true, Instant.now()));
        assertEquals(ResultCacheInvalidationOutcome.APPLIED, cache.applyRemote(first)); // evicted, applied again (safe)
    }

    @Test void sharedCacheGivesReadAfterWriteAcrossTenReplicas() {
        var shared = new MemoryResultCache();
        var replicas = new ArrayList<PropagatingResultCache>();
        for (int i = 0; i < 10; i++)
            replicas.add(new PropagatingResultCache(shared, new CapturingPublisher(), NS, "pod-" + i, Duration.ofSeconds(1), 16, null, null));
        long stale = replicas.get(3).generation();
        assertTrue(replicas.get(3).trySetResult("q", ROWS, TTL, stale));
        for (var r : replicas) assertNotNull(r.tryGetResult("q"));
        replicas.get(0).invalidateAll(); // a write on one replica
        for (var r : replicas) assertNull(r.tryGetResult("q"));
        for (var r : replicas) assertFalse(r.trySetResult("q", ROWS, TTL, stale));
    }

    @Test void replicaLocalCachesConvergeWhenEventsAreFannedOutWithRedelivery() {
        var caches = new ArrayList<PropagatingResultCache>();
        var events = new ArrayList<ResultCacheInvalidation>();
        for (int i = 0; i < 10; i++)
            caches.add(new PropagatingResultCache(new MemoryResultCache(), events::add, NS, "pod-" + i, Duration.ofSeconds(1), 16, null, null));
        for (var c : caches) assertTrue(c.trySetResult("q", ROWS, TTL, c.generation()));
        caches.get(4).invalidateAll();
        assertEquals(1, events.size());
        for (int round = 0; round < 2; round++) // at-least-once: every event delivered twice
            for (var c : caches) c.applyRemote(events.get(0));
        for (var c : caches) assertNull(c.tryGetResult("q"));
    }

    @Test void batchedReadsAndWritesPassThroughAndAreFencedByGeneration() {
        var cache = new PropagatingResultCache(new FlakyCache(), new CapturingPublisher(), NS);
        long generation = cache.generation();

        int stored = cache.storeAsync(List.of(new ResultCacheEntry("a", ROWS), new ResultCacheEntry("b", ROWS)), TTL, generation).join();
        var lookup = cache.lookupAsync(List.of("a", "missing", "b")).join();

        assertEquals(2, stored);
        assertEquals(generation, lookup.generation());
        assertNotNull(lookup.results().get(0));
        assertNull(lookup.results().get(1));
        assertNotNull(lookup.results().get(2));

        int unavailable = cache.storeAsync(List.of(new ResultCacheEntry("c", ROWS)), TTL, PropagatingResultCache.UNAVAILABLE_GENERATION).join();
        assertEquals(0, unavailable);
        assertNull(cache.tryGetResult("c"));
    }

    @Test void aFailingBackendDegradesBatchesToAllMissAndZeroStoredNeverAnError() {
        var failures = new ArrayList<String>();
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-1", Duration.ofSeconds(1), 16,
                (op, e) -> failures.add(op), null);
        long generation = cache.generation();

        inner.throwOnAccess = true;
        var lookup = cache.lookupAsync(List.of("a", "b")).join();
        int stored = cache.storeAsync(List.of(new ResultCacheEntry("a", ROWS)), TTL, generation).join();

        assertEquals(PropagatingResultCache.UNAVAILABLE_GENERATION, lookup.generation());
        assertEquals(2, lookup.results().size());
        assertNull(lookup.results().get(0));
        assertNull(lookup.results().get(1));
        assertEquals(0, stored);
        assertEquals(List.of("get", "set"), failures);
    }

    @Test void aSuspectCacheAnswersBatchesWithoutTouchingTheBackend() {
        var inner = new FlakyCache();
        var now = new AtomicLong(0);
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), NS, "pod-1", Duration.ofSeconds(1), 16, null, now::get);
        long generation = cache.generation();
        cache.trySetResult("q", ROWS, TTL, generation);

        inner.down = true;
        cache.invalidateAll();
        assertTrue(cache.isSuspect());

        var lookup = cache.lookupAsync(List.of("q")).join();
        assertEquals(PropagatingResultCache.UNAVAILABLE_GENERATION, lookup.generation());
        assertNull(lookup.results().get(0));
        assertEquals(0, cache.storeAsync(List.of(new ResultCacheEntry("q", ROWS)), TTL, generation).join().intValue());

        inner.down = false;
        now.addAndGet(Duration.ofSeconds(2).toNanos());
        var healed = cache.lookupAsync(List.of("q")).join();
        assertFalse(cache.isSuspect());
        assertNull(healed.results().get(0)); // the heal invalidated the old row: a miss, never stale data
    }

    static final class CapturingPublisher implements IResultCacheInvalidationPublisher {
        final List<ResultCacheInvalidation> published = new ArrayList<>();
        boolean fail;
        @Override public void publish(ResultCacheInvalidation i) {
            if (fail) throw new IllegalStateException("broker down");
            published.add(i);
        }
    }

    static final class FlakyCache implements IResultCache {
        final MemoryResultCache cache = new MemoryResultCache();
        boolean down, throwOnAccess;
        int invalidateCalls, invalidateAttempts;
        private void check() { if (throwOnAccess) throw new IllegalStateException("cache unavailable"); }
        @Override public long generation() { check(); return cache.generation(); }
        @Override public CachedResult tryGetResult(String k) { check(); return cache.tryGetResult(k); }
        @Override public boolean trySetResult(String k, ExecutionResult r, Duration t, long g) { check(); return cache.trySetResult(k, r, t, g); }
        @Override public ResultHandle tryGetHandle(String t) { check(); return cache.tryGetHandle(t); }
        @Override public void setHandle(String t, ResultHandle h, Duration ttl) { check(); cache.setHandle(t, h, ttl); }
        @Override public void invalidateAll() {
            invalidateAttempts++;
            if (down || throwOnAccess) throw new IllegalStateException("cache unavailable");
            invalidateCalls++;
            cache.invalidateAll();
        }
    }
}
