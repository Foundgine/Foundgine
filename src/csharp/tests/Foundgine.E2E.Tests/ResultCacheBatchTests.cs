using Foundgine.Core.Execution;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.E2E.Tests;

/// <summary>Mirrors the Java <c>ResultCacheBatchTest</c> and <c>ResultCachePrefetcherTest</c>.</summary>
public sealed class ResultCacheBatchTests
{
    private static readonly ExecutionResult Rows = new(Array.Empty<ExecutionRow>());
    private static readonly TimeSpan Ttl = TimeSpan.FromMinutes(5);

    [Fact]
    public async Task Synchronous_cache_is_read_key_by_key_with_the_generation_observed_before_the_reads()
    {
        var cache = new MemoryResultCache();
        var generation = cache.Generation;
        Assert.True(cache.TrySetResult("a", Rows, Ttl, generation));
        Assert.True(cache.TrySetResult("c", Rows, Ttl, generation));

        var lookup = await cache.LookupBatchAsync(["a", "b", "c"]);

        Assert.Equal(generation, lookup.Generation);
        Assert.Equal(3, lookup.Results.Count);
        Assert.NotNull(lookup.Results[0]);
        Assert.Null(lookup.Results[1]);
        Assert.NotNull(lookup.Results[2]);
    }

    [Fact]
    public async Task Synchronous_store_counts_only_accepted_entries()
    {
        var cache = new MemoryResultCache();
        var stale = cache.Generation;
        cache.InvalidateAll();
        ResultCacheEntry[] entries = [new("a", Rows), new("b", Rows)];

        Assert.Equal(0, await cache.StoreBatchAsync(entries, Ttl, stale));
        Assert.False(cache.TryGetResult("a", out _));

        Assert.Equal(2, await cache.StoreBatchAsync(entries, Ttl, cache.Generation));
        Assert.True(cache.TryGetResult("b", out _));
    }

    [Fact]
    public async Task An_async_cache_is_called_once_for_the_whole_batch()
    {
        var cache = new CountingAsyncCache();
        var generation = cache.Generation;

        var stored = await cache.StoreBatchAsync([new ResultCacheEntry("a", Rows), new ResultCacheEntry("b", Rows)], Ttl, generation);
        var lookup = await cache.LookupBatchAsync(["a", "b", "zzz"]);

        Assert.Equal(2, stored);
        Assert.Equal(1, cache.StoreCalls);
        Assert.Equal(1, cache.LookupCalls);
        Assert.Equal(0, cache.SingleReads);
        Assert.NotNull(lookup.Results[0]);
        Assert.Null(lookup.Results[2]);
    }

    [Fact]
    public async Task A_failing_cache_fails_the_awaited_batch()
    {
        var broken = new ThrowingCache();
        await Assert.ThrowsAsync<InvalidOperationException>(async () => await broken.LookupBatchAsync(["a"]));
        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await broken.StoreBatchAsync([new ResultCacheEntry("a", Rows)], Ttl, 0));
    }

    [Fact]
    public void Nothing_is_prefetched_for_a_document_no_authorized_caller_has_used()
    {
        Assert.Null(new ResultCachePrefetcher().TryBegin(new MemoryResultCache(), "query { a }"));
    }

    [Fact]
    public async Task The_speculative_read_is_reused_only_when_the_authorized_keys_are_exactly_the_remembered_ones()
    {
        var cache = new ReadCountingCache();
        cache.TrySetResult("k1", Rows, TimeSpan.FromMinutes(1), cache.Generation);
        var prefetcher = new ResultCachePrefetcher();
        prefetcher.Remember("doc", ["k1", "k2"]);

        var prefetch = prefetcher.TryBegin(cache, "doc");
        Assert.NotNull(prefetch);
        var speculativeReads = cache.Reads;
        Assert.Equal(2, speculativeReads);

        var same = await ResultCachePrefetch.ResolveAsync(prefetch, cache, ["k1", "k2"]);
        Assert.True(same.Reused);
        Assert.NotNull(same.Lookup.Results[0]);
        Assert.Null(same.Lookup.Results[1]);
        Assert.Equal(speculativeReads, cache.Reads); // no second read

        Assert.False((await ResultCachePrefetch.ResolveAsync(prefetch, cache, ["k2", "k1"])).Reused);
        var narrower = await ResultCachePrefetch.ResolveAsync(prefetch, cache, ["k1"]);
        Assert.False(narrower.Reused);
        Assert.NotNull(narrower.Lookup.Results[0]);
    }

    [Fact]
    public async Task A_prefetch_is_never_reused_for_a_different_cache_instance()
    {
        var first = new MemoryResultCache();
        var second = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher();
        prefetcher.Remember("doc", ["k1"]);

        var prefetch = prefetcher.TryBegin(first, "doc");
        Assert.False((await ResultCachePrefetch.ResolveAsync(prefetch, second, ["k1"])).Reused);
    }

    [Fact]
    public async Task Resolve_without_a_prefetch_does_an_ordinary_batched_lookup()
    {
        var resolved = await ResultCachePrefetch.ResolveAsync(null, new MemoryResultCache(), ["k1"]);
        Assert.False(resolved.Reused);
        Assert.Single(resolved.Lookup.Results);
    }

    [Fact]
    public async Task A_failed_speculative_read_is_observed_and_never_escapes_unless_it_is_used()
    {
        var broken = new ThrowingCache();
        var healthy = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher();
        prefetcher.Remember("doc", ["k1"]);

        var prefetch = prefetcher.TryBegin(broken, "doc"); // must not throw
        Assert.NotNull(prefetch);

        Assert.False((await ResultCachePrefetch.ResolveAsync(prefetch, healthy, ["k1"])).Reused);
        await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await ResultCachePrefetch.ResolveAsync(prefetch, broken, ["k1"]));
    }

    [Fact]
    public void Remembered_keys_are_bounded_and_the_oldest_document_is_forgotten_first()
    {
        var cache = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher(4);
        prefetcher.Remember("doc1", ["a", "b"]);
        prefetcher.Remember("doc2", ["c", "d"]);
        prefetcher.Remember("doc3", ["e", "f"]);

        Assert.Null(prefetcher.TryBegin(cache, "doc1"));
        Assert.NotNull(prefetcher.TryBegin(cache, "doc2"));
        Assert.NotNull(prefetcher.TryBegin(cache, "doc3"));
    }

    [Fact]
    public void Empty_or_oversized_key_sets_are_not_remembered()
    {
        var cache = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher(3);
        prefetcher.Remember("empty", []);
        prefetcher.Remember("huge", ["a", "b", "c", "d"]);
        Assert.Null(prefetcher.TryBegin(cache, "empty"));
        Assert.Null(prefetcher.TryBegin(cache, "huge"));
    }

    [Fact]
    public async Task A_changed_key_set_replaces_the_hint_and_keeps_the_accounting_exact()
    {
        var cache = new MemoryResultCache();
        var prefetcher = new ResultCachePrefetcher(4);
        prefetcher.Remember("doc1", ["a", "b"]);
        prefetcher.Remember("doc1", ["a"]); // shrinks: only 1 key is now counted
        prefetcher.Remember("doc2", ["c", "d", "e"]); // 1 + 3 = 4, nothing evicted

        Assert.NotNull(prefetcher.TryBegin(cache, "doc1"));
        Assert.NotNull(prefetcher.TryBegin(cache, "doc2"));
        Assert.True((await ResultCachePrefetch.ResolveAsync(prefetcher.TryBegin(cache, "doc1"), cache, ["a"])).Reused);
    }

    [Fact]
    public void Invalid_arguments_are_rejected()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() => new ResultCachePrefetcher(0));
        Assert.Throws<ArgumentNullException>(() => new ResultCachePrefetcher().TryBegin(null!, "doc"));
        Assert.Throws<ArgumentNullException>(() => new ResultCachePrefetcher().Remember(null!, ["a"]));
    }

    private sealed class CountingAsyncCache : IAsyncResultCache
    {
        private readonly MemoryResultCache _inner = new();
        public int LookupCalls { get; private set; }
        public int StoreCalls { get; private set; }
        public int SingleReads { get; private set; }

        public Task<ResultCacheLookup> LookupAsync(IReadOnlyList<string> keys, CancellationToken cancellationToken = default)
        {
            LookupCalls++;
            var generation = _inner.Generation;
            var results = new CachedResult?[keys.Count];
            for (var i = 0; i < keys.Count; i++)
                if (_inner.TryGetResult(keys[i], out var hit)) results[i] = hit;
            return Task.FromResult(new ResultCacheLookup(generation, results));
        }

        public Task<int> StoreAsync(IReadOnlyList<ResultCacheEntry> entries, TimeSpan ttl, long observedGeneration,
            CancellationToken cancellationToken = default)
        {
            StoreCalls++;
            var stored = entries.Count(e => _inner.TrySetResult(e.Key, e.Result, ttl, observedGeneration));
            return Task.FromResult(stored);
        }

        public long Generation => _inner.Generation;
        public bool TryGetResult(string key, out CachedResult result) { SingleReads++; return _inner.TryGetResult(key, out result); }
        public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration) => _inner.TrySetResult(key, result, ttl, observedGeneration);
        public bool TryGetHandle(string token, out ResultHandle handle) => _inner.TryGetHandle(token, out handle);
        public void SetHandle(string token, ResultHandle handle, TimeSpan ttl) => _inner.SetHandle(token, handle, ttl);
        public void InvalidateAll() => _inner.InvalidateAll();
    }

    private sealed class ReadCountingCache : IResultCache
    {
        private readonly MemoryResultCache _inner = new();
        public int Reads { get; private set; }
        public long Generation => _inner.Generation;
        public bool TryGetResult(string key, out CachedResult result) { Reads++; return _inner.TryGetResult(key, out result); }
        public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration) => _inner.TrySetResult(key, result, ttl, observedGeneration);
        public bool TryGetHandle(string token, out ResultHandle handle) => _inner.TryGetHandle(token, out handle);
        public void SetHandle(string token, ResultHandle handle, TimeSpan ttl) => _inner.SetHandle(token, handle, ttl);
        public void InvalidateAll() => _inner.InvalidateAll();
    }

    private sealed class ThrowingCache : IResultCache
    {
        private static InvalidOperationException Down() => new("Cache unavailable.");
        public long Generation => throw Down();
        public bool TryGetResult(string key, out CachedResult result) => throw Down();
        public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration) => throw Down();
        public bool TryGetHandle(string token, out ResultHandle handle) => throw Down();
        public void SetHandle(string token, ResultHandle handle, TimeSpan ttl) => throw Down();
        public void InvalidateAll() => throw Down();
    }
}
