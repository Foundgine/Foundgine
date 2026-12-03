using Foundgine.Core.Execution;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.E2E.Tests;

/// <summary>Mirrors the Java <c>PropagatingResultCacheTest</c>. Replicas are objects in one process.</summary>
public sealed class PropagatingResultCacheTests
{
    private const string Ns = "orders-prod";
    private static readonly ExecutionResult Rows = new(Array.Empty<ExecutionRow>());
    private static readonly TimeSpan Ttl = TimeSpan.FromMinutes(5);

    [Fact]
    public void InvalidateAll_invalidates_inner_and_publishes_one_event()
    {
        var inner = new FlakyCache();
        var publisher = new CapturingPublisher();
        var cache = new PropagatingResultCache(inner, publisher, Ns, "pod-1");

        cache.InvalidateAll();

        Assert.Equal(1, inner.InvalidateCalls);
        var published = Assert.Single(publisher.Published);
        Assert.Equal("pod-1", published.OriginReplicaId);
        Assert.True(published.OriginApplied);
    }

    [Fact]
    public void Publisher_failure_never_escapes_and_does_not_make_the_cache_suspect()
    {
        var failures = new List<string>();
        var cache = new PropagatingResultCache(new FlakyCache(), new CapturingPublisher { Throw = true }, Ns,
            onFailure: (operation, _) => failures.Add(operation));

        cache.InvalidateAll();

        Assert.False(cache.IsSuspect);
        Assert.Equal("publish", Assert.Single(failures));
    }

    [Fact]
    public void Failed_inner_invalidation_serves_no_rows_and_heals_when_the_backend_returns()
    {
        var inner = new FlakyCache();
        var publisher = new CapturingPublisher();
        var cache = new PropagatingResultCache(inner, publisher, Ns, "pod-1", healInterval: TimeSpan.Zero);
        var generation = cache.Generation;
        Assert.True(cache.TrySetResult("q", Rows, Ttl, generation));

        inner.Down = true;
        cache.InvalidateAll(); // must not throw

        Assert.True(cache.IsSuspect);
        Assert.False(publisher.Published[0].OriginApplied);
        Assert.False(cache.TryGetResult("q", out _));
        Assert.Equal(-1, cache.Generation);
        Assert.False(cache.TrySetResult("q2", Rows, Ttl, generation));

        inner.Down = false;
        Assert.False(cache.TryGetResult("q", out _)); // heal invalidated the old row: a miss, never stale data
        Assert.False(cache.IsSuspect);
        Assert.True(cache.TrySetResult("q3", Rows, Ttl, cache.Generation));
        Assert.True(cache.TryGetResult("q3", out _));
    }

    [Fact]
    public void Heal_attempts_are_paced()
    {
        var inner = new FlakyCache();
        var time = new ManualTime();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns, "pod-1",
            healInterval: TimeSpan.FromSeconds(1), timeProvider: time);
        inner.Down = true;
        cache.InvalidateAll();
        var attempts = inner.InvalidateAttempts;

        for (var i = 0; i < 20; i++) Assert.False(cache.TryGetResult("q", out _));
        Assert.Equal(attempts, inner.InvalidateAttempts);

        time.Advance(TimeSpan.FromSeconds(2));
        Assert.False(cache.TryGetResult("q", out _));
        Assert.Equal(attempts + 1, inner.InvalidateAttempts);
    }

    [Fact]
    public void Backend_errors_degrade_to_a_miss_never_a_hit()
    {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns);
        var generation = cache.Generation;
        Assert.True(cache.TrySetResult("q", Rows, Ttl, generation));

        inner.ThrowOnAccess = true;

        Assert.False(cache.TryGetResult("q", out _));
        Assert.False(cache.TrySetResult("q", Rows, Ttl, generation));
        Assert.Equal(-1, cache.Generation);
        Assert.False(cache.TryGetHandle("h", out _));
        cache.SetHandle("h", new ResultHandle(null!, "p", DateTimeOffset.UtcNow.AddMinutes(1)), Ttl); // no throw
    }

    [Fact]
    public void ApplyRemote_is_idempotent_by_event_id()
    {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns, "pod-2");
        var evt = new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow);

        Assert.Equal(ResultCacheInvalidationOutcome.Applied, cache.ApplyRemote(evt));
        Assert.Equal(ResultCacheInvalidationOutcome.Duplicate, cache.ApplyRemote(evt));
        Assert.Equal(1, inner.InvalidateCalls);
    }

    [Fact]
    public void ApplyRemote_ignores_other_namespaces_and_own_applied_events_but_applies_own_failed_ones()
    {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns, "pod-1");

        Assert.Equal(ResultCacheInvalidationOutcome.IgnoredNamespace,
            cache.ApplyRemote(new ResultCacheInvalidation(Guid.NewGuid(), "other", "pod-9", true, DateTimeOffset.UtcNow)));
        Assert.Equal(ResultCacheInvalidationOutcome.IgnoredOwnOrigin,
            cache.ApplyRemote(new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow)));
        Assert.Equal(0, inner.InvalidateCalls);
        Assert.Equal(ResultCacheInvalidationOutcome.Applied,
            cache.ApplyRemote(new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", false, DateTimeOffset.UtcNow)));
        Assert.Equal(1, inner.InvalidateCalls);
    }

    [Fact]
    public void ApplyRemote_failure_throws_is_retried_and_only_then_remembered()
    {
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns, "pod-2");
        var evt = new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow);

        inner.Down = true;
        Assert.Throws<InvalidOperationException>(() => cache.ApplyRemote(evt));
        inner.Down = false;
        Assert.Equal(ResultCacheInvalidationOutcome.Applied, cache.ApplyRemote(evt));
        Assert.Equal(ResultCacheInvalidationOutcome.Duplicate, cache.ApplyRemote(evt));
    }

    [Fact]
    public void Dedupe_memory_is_bounded()
    {
        var cache = new PropagatingResultCache(new FlakyCache(), new CapturingPublisher(), Ns, "pod-2", dedupeCapacity: 2);
        var first = new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow);
        cache.ApplyRemote(first);
        cache.ApplyRemote(new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow));
        cache.ApplyRemote(new ResultCacheInvalidation(Guid.NewGuid(), Ns, "pod-1", true, DateTimeOffset.UtcNow));

        Assert.Equal(ResultCacheInvalidationOutcome.Applied, cache.ApplyRemote(first)); // evicted, applied again (safe)
    }

    [Fact]
    public void Shared_cache_gives_read_after_write_across_ten_replicas()
    {
        var shared = new MemoryResultCache();
        var replicas = Enumerable.Range(0, 10)
            .Select(i => new PropagatingResultCache(shared, new CapturingPublisher(), Ns, "pod-" + i))
            .ToList();
        var stale = replicas[3].Generation;
        Assert.True(replicas[3].TrySetResult("q", Rows, Ttl, stale));
        Assert.All(replicas, r => Assert.True(r.TryGetResult("q", out _)));

        replicas[0].InvalidateAll(); // a write on one replica

        Assert.All(replicas, r => Assert.False(r.TryGetResult("q", out _)));
        Assert.All(replicas, r => Assert.False(r.TrySetResult("q", Rows, Ttl, stale)));
    }

    [Fact]
    public void Replica_local_caches_converge_when_events_are_fanned_out_with_redelivery()
    {
        var events = new List<ResultCacheInvalidation>();
        var caches = Enumerable.Range(0, 10)
            .Select(i => new PropagatingResultCache(new MemoryResultCache(), new CapturingPublisher(events), Ns, "pod-" + i))
            .ToList();
        foreach (var c in caches) Assert.True(c.TrySetResult("q", Rows, Ttl, c.Generation));

        caches[4].InvalidateAll();

        var evt = Assert.Single(events);
        for (var round = 0; round < 2; round++) // at-least-once: every event delivered twice
            foreach (var c in caches) c.ApplyRemote(evt);
        Assert.All(caches, c => Assert.False(c.TryGetResult("q", out _)));
    }

    [Fact]
    public async Task Batched_reads_and_writes_pass_through_and_are_fenced_by_generation()
    {
        var cache = new PropagatingResultCache(new FlakyCache(), new CapturingPublisher(), Ns);
        var generation = cache.Generation;

        var stored = await cache.StoreAsync([new ResultCacheEntry("a", Rows), new ResultCacheEntry("b", Rows)], Ttl, generation);
        var lookup = await cache.LookupAsync(["a", "missing", "b"]);

        Assert.Equal(2, stored);
        Assert.Equal(generation, lookup.Generation);
        Assert.NotNull(lookup.Results[0]);
        Assert.Null(lookup.Results[1]);
        Assert.NotNull(lookup.Results[2]);

        var unavailable = await cache.StoreAsync([new ResultCacheEntry("c", Rows)], Ttl, PropagatingResultCache.UnavailableGeneration);
        Assert.Equal(0, unavailable);
        Assert.False(cache.TryGetResult("c", out _));
    }

    [Fact]
    public async Task A_failing_backend_degrades_batches_to_all_miss_and_zero_stored_never_an_error()
    {
        var failures = new List<string>();
        var inner = new FlakyCache();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns, "pod-1",
            onFailure: (operation, _) => failures.Add(operation));
        var generation = cache.Generation;

        inner.ThrowOnAccess = true;
        var lookup = await cache.LookupAsync(["a", "b"]);
        var stored = await cache.StoreAsync([new ResultCacheEntry("a", Rows)], Ttl, generation);

        Assert.Equal(PropagatingResultCache.UnavailableGeneration, lookup.Generation);
        Assert.Equal(2, lookup.Results.Count);
        Assert.Null(lookup.Results[0]);
        Assert.Null(lookup.Results[1]);
        Assert.Equal(0, stored);
        Assert.Equal(new List<string> { "get", "set" }, failures);
    }

    [Fact]
    public async Task A_suspect_cache_answers_batches_without_touching_the_backend()
    {
        var inner = new FlakyCache();
        var time = new ManualTime();
        var cache = new PropagatingResultCache(inner, new CapturingPublisher(), Ns, "pod-1",
            healInterval: TimeSpan.FromSeconds(1), timeProvider: time);
        var generation = cache.Generation;
        cache.TrySetResult("q", Rows, Ttl, generation);

        inner.Down = true;
        cache.InvalidateAll();
        Assert.True(cache.IsSuspect);

        var lookup = await cache.LookupAsync(["q"]);
        Assert.Equal(PropagatingResultCache.UnavailableGeneration, lookup.Generation);
        Assert.Null(lookup.Results[0]);
        Assert.Equal(0, await cache.StoreAsync([new ResultCacheEntry("q", Rows)], Ttl, generation));

        inner.Down = false;
        time.Advance(TimeSpan.FromSeconds(2));
        var healed = await cache.LookupAsync(["q"]);
        Assert.False(cache.IsSuspect);
        Assert.Null(healed.Results[0]); // the heal invalidated the old row: a miss, never stale data
    }

    private sealed class CapturingPublisher : IResultCacheInvalidationPublisher
    {
        public CapturingPublisher(List<ResultCacheInvalidation>? sink = null) => Published = sink ?? new List<ResultCacheInvalidation>();
        public List<ResultCacheInvalidation> Published { get; }
        public bool Throw { get; set; }
        public void Publish(ResultCacheInvalidation invalidation)
        {
            if (Throw) throw new InvalidOperationException("Broker down.");
            Published.Add(invalidation);
        }
    }

    private sealed class ManualTime : TimeProvider
    {
        private DateTimeOffset _now = new(2026, 12, 3, 0, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => _now;
        public void Advance(TimeSpan by) => _now += by;
    }

    private sealed class FlakyCache : IResultCache
    {
        private readonly MemoryResultCache _cache = new();
        public bool Down { get; set; }
        public bool ThrowOnAccess { get; set; }
        public int InvalidateCalls { get; private set; }
        public int InvalidateAttempts { get; private set; }

        private void Check()
        {
            if (ThrowOnAccess) throw new InvalidOperationException("Cache unavailable.");
        }

        public long Generation { get { Check(); return _cache.Generation; } }
        public bool TryGetResult(string key, out CachedResult result) { Check(); return _cache.TryGetResult(key, out result); }
        public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration) { Check(); return _cache.TrySetResult(key, result, ttl, observedGeneration); }
        public bool TryGetHandle(string token, out ResultHandle handle) { Check(); return _cache.TryGetHandle(token, out handle); }
        public void SetHandle(string token, ResultHandle handle, TimeSpan ttl) { Check(); _cache.SetHandle(token, handle, ttl); }

        public void InvalidateAll()
        {
            InvalidateAttempts++;
            if (Down || ThrowOnAccess) throw new InvalidOperationException("Cache unavailable.");
            InvalidateCalls++;
            _cache.InvalidateAll();
        }
    }
}
