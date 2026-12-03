using System.Collections.Concurrent;
using Foundgine.Core.Semantic;
using Foundgine.Core.Execution;

namespace Foundgine.Runtime;

/// <summary>Invalidation surface shared by the read engine's result cache and the mutation engine.</summary>
public interface IResultCacheInvalidator
{
    /// <summary>Drops every cached result and bumps the generation so in-flight reads cannot repopulate stale rows.</summary>
    void InvalidateAll();
}

/// <summary>
/// Opt-in cache of authorized result rows. A hit never replaces authentication, warrant verification,
/// revocation checks, semantic resolution or authorization: the engine runs all of them first and consults
/// this cache only immediately before provider dispatch. Keys are derived server-side from the authority
/// partition, the authorization fingerprint, the exact plan and the runtime context, and are never handed to clients.
/// </summary>
public interface IResultCache : IResultCacheInvalidator
{
    long Generation { get; }
    bool TryGetResult(string key, out CachedResult result);

    /// <summary>Stores rows only if <paramref name="observedGeneration"/> is still current. Returns whether it stored.</summary>
    bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration);

    bool TryGetHandle(string token, out ResultHandle handle);
    void SetHandle(string token, ResultHandle handle, TimeSpan ttl);
}

public sealed record CachedResult(ExecutionResult Result, DateTimeOffset CachedAt, DateTimeOffset ExpiresAt);

/// <summary>Server-side record behind an opaque handle: the request with its warrant removed, and the authority partition. No credential.</summary>
public sealed record ResultHandle(SemanticRequest Request, string Partition, DateTimeOffset ExpiresAt);

/// <summary>Bounded process-local result cache with TTL and FIFO eviction. Lookups are lock-free.</summary>
public sealed class MemoryResultCache : IResultCache
{
    private readonly ConcurrentDictionary<string, CachedResult> _results = new(StringComparer.Ordinal);
    private readonly ConcurrentDictionary<string, ResultHandle> _handles = new(StringComparer.Ordinal);
    private readonly Queue<string> _resultOrder = new();
    private readonly Queue<string> _handleOrder = new();
    private readonly object _gate = new();
    private readonly int _maxEntries;
    private readonly TimeProvider _time;
    private long _generation;

    public MemoryResultCache(int maxEntries = 1024, TimeProvider? timeProvider = null)
    {
        if (maxEntries <= 0) throw new ArgumentOutOfRangeException(nameof(maxEntries));
        _maxEntries = maxEntries;
        _time = timeProvider ?? TimeProvider.System;
    }

    public long Generation => Interlocked.Read(ref _generation);
    public int ResultCount => _results.Count;

    public bool TryGetResult(string key, out CachedResult result)
    {
        if (_results.TryGetValue(key, out var found) && found.ExpiresAt > _time.GetUtcNow())
        {
            result = found;
            return true;
        }
        result = null!;
        return false;
    }

    public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration)
    {
        if (ttl <= TimeSpan.Zero) return false;
        var now = _time.GetUtcNow();
        var entry = new CachedResult(result, now, now + ttl);
        lock (_gate)
        {
            if (observedGeneration != Interlocked.Read(ref _generation)) return false;
            if (_results.ContainsKey(key))
            {
                _results[key] = entry;
                return true;
            }
            Evict(_results, _resultOrder);
            _results[key] = entry;
            _resultOrder.Enqueue(key);
            return true;
        }
    }

    public bool TryGetHandle(string token, out ResultHandle handle)
    {
        if (_handles.TryGetValue(token, out var found) && found.ExpiresAt > _time.GetUtcNow())
        {
            handle = found;
            return true;
        }
        handle = null!;
        return false;
    }

    public void SetHandle(string token, ResultHandle handle, TimeSpan ttl)
    {
        if (ttl <= TimeSpan.Zero) return;
        var entry = handle with { ExpiresAt = _time.GetUtcNow() + ttl };
        lock (_gate)
        {
            if (_handles.ContainsKey(token))
            {
                _handles[token] = entry;
                return;
            }
            Evict(_handles, _handleOrder);
            _handles[token] = entry;
            _handleOrder.Enqueue(token);
        }
    }

    public void InvalidateAll()
    {
        lock (_gate)
        {
            Interlocked.Increment(ref _generation);
            _results.Clear();
            _resultOrder.Clear();
            // Handles carry no rows; they stay valid and simply re-execute on the next fetch.
        }
    }

    private void Evict<T>(ConcurrentDictionary<string, T> map, Queue<string> order)
    {
        while (map.Count >= _maxEntries && order.Count > 0)
            map.TryRemove(order.Dequeue(), out _);
    }
}
