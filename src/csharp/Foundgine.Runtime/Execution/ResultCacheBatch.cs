using System.Collections.Concurrent;
using Foundgine.Core.Execution;

namespace Foundgine.Runtime;

/// <summary>
/// Answer to a batched lookup. <see cref="Results"/> has one slot per requested key (null = miss).
/// <see cref="Generation"/> was observed no later than the lookup, so it is safe to pass to a later store.
/// </summary>
public sealed record ResultCacheLookup(long Generation, IReadOnlyList<CachedResult?> Results);

public sealed record ResultCacheEntry(string Key, ExecutionResult Result);

/// <summary>
/// Optional surface for caches that live across a network: one non-blocking round trip for any number of keys.
/// </summary>
public interface IAsyncResultCache : IResultCache
{
    Task<ResultCacheLookup> LookupAsync(IReadOnlyList<string> keys, CancellationToken cancellationToken = default);

    /// <summary>Stores the entries only while <paramref name="observedGeneration"/> is current. Returns how many were stored.</summary>
    Task<int> StoreAsync(IReadOnlyList<ResultCacheEntry> entries, TimeSpan ttl, long observedGeneration,
        CancellationToken cancellationToken = default);
}

public static class ResultCacheBatchExtensions
{
    public static Task<ResultCacheLookup> LookupBatchAsync(this IResultCache cache, IReadOnlyList<string> keys,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(cache);
        ArgumentNullException.ThrowIfNull(keys);
        return cache is IAsyncResultCache asynchronous
            ? asynchronous.LookupAsync(keys, cancellationToken)
            : Task.FromResult(LookupSynchronously(cache, keys));
    }

    public static Task<int> StoreBatchAsync(this IResultCache cache, IReadOnlyList<ResultCacheEntry> entries,
        TimeSpan ttl, long observedGeneration, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(cache);
        ArgumentNullException.ThrowIfNull(entries);
        if (cache is IAsyncResultCache asynchronous)
            return asynchronous.StoreAsync(entries, ttl, observedGeneration, cancellationToken);

        var stored = 0;
        foreach (var entry in entries)
            if (cache.TrySetResult(entry.Key, entry.Result, ttl, observedGeneration))
                stored++;
        return Task.FromResult(stored);
    }

    private static ResultCacheLookup LookupSynchronously(IResultCache cache, IReadOnlyList<string> keys)
    {
        var generation = cache.Generation; // before the reads: an invalidation in between rejects the later store
        var results = new CachedResult?[keys.Count];
        for (var i = 0; i < keys.Count; i++)
            if (cache.TryGetResult(keys[i], out var hit))
                results[i] = hit;
        return new ResultCacheLookup(generation, results);
    }
}

/// <summary>
/// Starts a cache read while the caller is still being authenticated and authorized.
/// </summary>
/// <remarks>
/// <para>
/// The real result keys are only known after authorization. This class therefore remembers, per request document, the
/// keys that an <em>authorized</em> earlier execution produced, and reads those speculatively next time. Nothing read
/// this way may be used until the current caller has been authenticated and authorized and has produced exactly the
/// same keys (<see cref="ResultCachePrefetch.ResolveAsync"/>); otherwise the speculative rows are discarded and the
/// authorized keys are looked up normally.
/// </para>
/// <para>
/// An unauthenticated caller cannot create hints, and can at most cause one cache read for a document that an
/// authorized caller already used.
/// </para>
/// </remarks>
public sealed class ResultCachePrefetcher
{
    private readonly ConcurrentDictionary<string, string[]> _hints = new(StringComparer.Ordinal);
    private readonly Queue<string> _order = new();
    private readonly object _gate = new();
    private readonly int _maxKeys;
    private int _keyCount; // guarded by _gate

    /// <param name="maxKeys">Total result keys remembered across all documents; the oldest documents are forgotten.</param>
    public ResultCachePrefetcher(int maxKeys = 8192)
    {
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(maxKeys);
        _maxKeys = maxKeys;
    }

    /// <summary>Returns null when nothing is known about this document yet.</summary>
    public ResultCachePrefetch? TryBegin(IResultCache cache, string documentKey)
    {
        ArgumentNullException.ThrowIfNull(cache);
        ArgumentNullException.ThrowIfNull(documentKey);
        return _hints.TryGetValue(documentKey, out var keys) ? new ResultCachePrefetch(cache, keys) : null;
    }

    /// <summary>Call only after the request was authenticated and authorized.</summary>
    public void Remember(string documentKey, IReadOnlyList<string> authorizedKeys)
    {
        ArgumentNullException.ThrowIfNull(documentKey);
        ArgumentNullException.ThrowIfNull(authorizedKeys);
        if (_hints.TryGetValue(documentKey, out var known) && ResultCachePrefetch.SameKeys(known, authorizedKeys))
            return;

        if (authorizedKeys.Count == 0 || authorizedKeys.Count > _maxKeys) return;

        var copy = authorizedKeys.ToArray();
        lock (_gate)
        {
            if (_hints.TryGetValue(documentKey, out var previous))
                _keyCount -= previous.Length;
            else
                _order.Enqueue(documentKey);

            _hints[documentKey] = copy;
            _keyCount += copy.Length;
            while (_keyCount > _maxKeys && _order.TryDequeue(out var oldest))
                if (_hints.TryRemove(oldest, out var removed))
                    _keyCount -= removed.Length;
        }
    }
}

/// <summary>One speculative read in flight.</summary>
public sealed class ResultCachePrefetch
{
    private readonly IResultCache _cache;
    private readonly string[] _keys;
    private readonly Task<ResultCacheLookup> _lookup;

    internal ResultCachePrefetch(IResultCache cache, string[] keys)
    {
        _cache = cache;
        _keys = keys;
        _lookup = StartAsync(cache, keys);
        // The request may be rejected before anyone awaits this read; its failure must still be observed.
        _ = _lookup.ContinueWith(static t => _ = t.Exception, CancellationToken.None,
            TaskContinuationOptions.OnlyOnFaulted | TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);
    }

    /// <summary>
    /// The lookup for <paramref name="authorizedKeys"/>: the speculative one when it asked the same cache for exactly
    /// those keys (<c>reused</c> true), otherwise a fresh one.
    /// </summary>
    public static async Task<(ResultCacheLookup Lookup, bool Reused)> ResolveAsync(ResultCachePrefetch? prefetch,
        IResultCache cache, IReadOnlyList<string> authorizedKeys, CancellationToken cancellationToken = default)
    {
        if (prefetch is not null && ReferenceEquals(prefetch._cache, cache) &&
            SameKeys(prefetch._keys, authorizedKeys))
            return (await prefetch._lookup.WaitAsync(cancellationToken).ConfigureAwait(false), true);

        return (await cache.LookupBatchAsync(authorizedKeys, cancellationToken).ConfigureAwait(false), false);
    }

    internal static bool SameKeys(string[] left, IReadOnlyList<string> right)
    {
        if (left.Length != right.Count) return false;
        for (var i = 0; i < left.Length; i++)
            if (!string.Equals(left[i], right[i], StringComparison.Ordinal))
                return false;
        return true;
    }

    private static async Task<ResultCacheLookup> StartAsync(IResultCache cache, string[] keys) =>
        await cache.LookupBatchAsync(keys).ConfigureAwait(false);
}
