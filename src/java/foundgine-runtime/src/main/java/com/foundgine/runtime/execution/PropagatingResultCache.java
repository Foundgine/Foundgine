package com.foundgine.runtime.execution;

import com.foundgine.core.execution.ExecutionResult;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * Wraps any {@link IResultCache} so that invalidation reaches every replica and so that an unhealthy cache backend can
 * never fail a request, a committed write, or authorization.
 *
 * <p>Authorization is unaffected: the engine authenticates, verifies the warrant and authorizes before it asks this
 * cache anything. A cache failure therefore degrades to "miss", never to "hit".
 *
 * <p>{@link #invalidateAll()} never throws. If the inner cache cannot be invalidated the wrapper becomes
 * <em>suspect</em>: every read is a miss and no row is stored until a later invalidation succeeds, which the wrapper
 * retries on its own at most once per heal interval. A replica-local inner cache is invalidated on other replicas by
 * {@link #applyRemote}. A shared inner cache (Redis) is already invalidated for everyone by the origin; the event is
 * then a durable confirmation and applying it twice only costs an extra generation bump.
 *
 * <p>Consistency: with a shared inner cache the generation bump completes before the mutation returns, so a read issued
 * afterwards on any replica misses (read-after-write). With replica-local caches other replicas converge when the event
 * arrives; until then staleness is bounded by the result cache TTL.
 */
public final class PropagatingResultCache implements IAsyncResultCache {
    /** Returned by {@link #generation()} when the backend is unavailable; no write can match it. */
    public static final long UNAVAILABLE_GENERATION = -1;

    private final IResultCache inner;
    private final IResultCacheInvalidationPublisher publisher;
    private final String namespace;
    private final String replicaId;
    private final int dedupeCapacity;
    private final long healIntervalNanos;
    private final BiConsumer<String, Exception> onFailure;
    private final LongSupplier nanoClock;
    private final Object gate = new Object();
    private final Set<UUID> seen = new HashSet<>();
    private final ArrayDeque<UUID> seenOrder = new ArrayDeque<>();
    private volatile boolean suspect;
    private long nextHealNanos; // guarded by gate

    public PropagatingResultCache(IResultCache inner, IResultCacheInvalidationPublisher publisher, String namespace) {
        this(inner, publisher, namespace, null, Duration.ofSeconds(1), 4096, null, null);
    }

    /**
     * @param replicaId stable per pod/process; {@code null} means a random id
     * @param healInterval minimum spacing of automatic retries while suspect; zero retries on every operation
     * @param dedupeCapacity how many applied event ids are remembered (oldest evicted first)
     * @param onFailure receives (operation, exception) for every swallowed failure; may be {@code null}
     * @param nanoClock monotonic clock for tests; {@code null} means {@link System#nanoTime}
     */
    public PropagatingResultCache(IResultCache inner, IResultCacheInvalidationPublisher publisher, String namespace,
            String replicaId, Duration healInterval, int dedupeCapacity, BiConsumer<String, Exception> onFailure,
            LongSupplier nanoClock) {
        if (inner == null) throw new IllegalArgumentException("inner is required");
        if (publisher == null) throw new IllegalArgumentException("publisher is required");
        if (namespace == null || namespace.isBlank()) throw new IllegalArgumentException("namespace is required");
        if (replicaId != null && replicaId.isBlank()) throw new IllegalArgumentException("replicaId must not be blank");
        if (healInterval == null || healInterval.isNegative()) throw new IllegalArgumentException("healInterval must not be negative");
        if (dedupeCapacity <= 0) throw new IllegalArgumentException("dedupeCapacity must be positive");
        this.inner = inner;
        this.publisher = publisher;
        this.namespace = namespace;
        this.replicaId = replicaId != null ? replicaId : UUID.randomUUID().toString();
        this.healIntervalNanos = healInterval.toNanos();
        this.dedupeCapacity = dedupeCapacity;
        this.onFailure = onFailure;
        this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
    }

    public String replicaId() { return replicaId; }
    public String namespace() { return namespace; }
    /** True while the inner cache could not be invalidated; reads miss and nothing is stored. */
    public boolean isSuspect() { return suspect; }

    @Override public long generation() {
        if (!healthy()) return UNAVAILABLE_GENERATION;
        try {
            return inner.generation();
        } catch (RuntimeException e) {
            report("generation", e);
            return UNAVAILABLE_GENERATION;
        }
    }

    @Override public CachedResult tryGetResult(String key) {
        if (!healthy()) return null;
        try {
            return inner.tryGetResult(key);
        } catch (RuntimeException e) {
            report("get", e);
            return null;
        }
    }

    @Override public boolean trySetResult(String key, ExecutionResult result, Duration ttl, long observedGeneration) {
        if (observedGeneration == UNAVAILABLE_GENERATION || !healthy()) return false;
        try {
            return inner.trySetResult(key, result, ttl, observedGeneration);
        } catch (RuntimeException e) {
            report("set", e);
            return false;
        }
    }

    /** Batched read. A failing or unhealthy inner cache answers all-miss with {@link #UNAVAILABLE_GENERATION}. */
    @Override public CompletableFuture<ResultCacheLookup> lookupAsync(List<String> keys) {
        if (keys == null) throw new IllegalArgumentException("keys is required");
        if (healthy()) {
            return ResultCacheBatch.lookupBatchAsync(inner, keys).handle((lookup, failure) -> {
                if (failure == null) return lookup;
                Throwable cause = unwrap(failure);
                if (cause instanceof CancellationException c) throw c;
                if (cause instanceof Error e) throw e;
                report("get", asException(cause));
                return allMiss(keys.size());
            });
        }
        return CompletableFuture.completedFuture(allMiss(keys.size()));
    }

    /** Batched write. Nothing is stored for an unavailable generation, while suspect, or when the inner cache fails. */
    @Override public CompletableFuture<Integer> storeAsync(List<ResultCacheEntry> entries, Duration ttl,
            long observedGeneration) {
        if (observedGeneration == UNAVAILABLE_GENERATION || !healthy()) return CompletableFuture.completedFuture(0);
        return ResultCacheBatch.storeBatchAsync(inner, entries, ttl, observedGeneration).handle((stored, failure) -> {
            if (failure == null) return stored;
            Throwable cause = unwrap(failure);
            if (cause instanceof CancellationException c) throw c;
            if (cause instanceof Error e) throw e;
            report("set", asException(cause));
            return 0;
        });
    }

    @Override public ResultHandle tryGetHandle(String token) {
        try {
            return inner.tryGetHandle(token);
        } catch (RuntimeException e) {
            report("get-handle", e);
            return null;
        }
    }

    @Override public void setHandle(String token, ResultHandle handle, Duration ttl) {
        try {
            inner.setHandle(token, handle, ttl);
        } catch (RuntimeException e) {
            report("set-handle", e);
        }
    }

    /** Invalidates locally, then announces the invalidation. Never throws. */
    @Override public void invalidateAll() {
        boolean applied;
        try {
            inner.invalidateAll();
            applied = true;
            suspect = false;
        } catch (RuntimeException e) {
            suspect = true;
            applied = false;
            synchronized (gate) { nextHealNanos = nanoClock.getAsLong() + healIntervalNanos; }
            report("invalidate", e);
        }
        try {
            publisher.publish(new ResultCacheInvalidation(UUID.randomUUID(), namespace, replicaId, applied, Instant.now()));
        } catch (RuntimeException e) {
            report("publish", e);
        }
    }

    /**
     * Applies an invalidation received from another replica. Idempotent by event id. Throws when the inner cache
     * cannot be invalidated so the broker or outbox retries; the id is remembered only after success.
     */
    public ResultCacheInvalidationOutcome applyRemote(ResultCacheInvalidation invalidation) {
        if (invalidation == null) throw new IllegalArgumentException("invalidation is required");
        if (!namespace.equals(invalidation.namespace())) return ResultCacheInvalidationOutcome.IGNORED_NAMESPACE;
        if (invalidation.originReplicaId().equals(replicaId) && invalidation.originApplied())
            return ResultCacheInvalidationOutcome.IGNORED_OWN_ORIGIN;
        synchronized (gate) {
            if (seen.contains(invalidation.eventId())) return ResultCacheInvalidationOutcome.DUPLICATE;
            inner.invalidateAll(); // may throw: not remembered, will be redelivered
            suspect = false;
            seen.add(invalidation.eventId());
            seenOrder.addLast(invalidation.eventId());
            while (seenOrder.size() > dedupeCapacity) seen.remove(seenOrder.removeFirst());
            return ResultCacheInvalidationOutcome.APPLIED;
        }
    }

    /** True when the inner cache may be consulted; retries a failed invalidation at most once per heal interval. */
    private boolean healthy() {
        if (!suspect) return true;
        synchronized (gate) {
            if (!suspect) return true;
            long now = nanoClock.getAsLong();
            if (now - nextHealNanos < 0) return false;
            nextHealNanos = now + healIntervalNanos;
            try {
                inner.invalidateAll();
                suspect = false;
                return true;
            } catch (RuntimeException e) {
                report("heal", e);
                return false;
            }
        }
    }

    private static ResultCacheLookup allMiss(int count) {
        List<CachedResult> misses = new ArrayList<>(count);
        for (int i = 0; i < count; i++) misses.add(null);
        return new ResultCacheLookup(UNAVAILABLE_GENERATION, misses);
    }

    private static Throwable unwrap(Throwable t) {
        while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
        return t;
    }

    private static Exception asException(Throwable t) {
        return t instanceof Exception e ? e : new IllegalStateException(t);
    }

    private void report(String operation, Exception e) {
        if (onFailure == null) return;
        try { onFailure.accept(operation, e); } catch (RuntimeException ignored) { /* diagnostics must not fail requests */ }
    }
}
