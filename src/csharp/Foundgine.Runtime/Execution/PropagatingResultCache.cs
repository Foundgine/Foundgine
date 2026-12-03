using Foundgine.Core.Execution;

namespace Foundgine.Runtime;

/// <summary>
/// Wraps any <see cref="IResultCache"/> so that invalidation reaches every replica and so that an unhealthy cache
/// backend can never fail a request, a committed write, or authorization.
/// </summary>
/// <remarks>
/// <para>
/// Authorization is unaffected: the engine authenticates, verifies the warrant and authorizes before it asks this
/// cache anything. A cache failure degrades to "miss", never to "hit".
/// </para>
/// <para>
/// <see cref="InvalidateAll"/> never throws. If the inner cache cannot be invalidated the wrapper becomes
/// <em>suspect</em>: every read is a miss and no row is stored until a later invalidation succeeds, which the wrapper
/// retries at most once per heal interval. A replica-local inner cache is invalidated on other replicas by
/// <see cref="ApplyRemote"/>. A shared inner cache (Redis) is already invalidated for everyone by the origin; the
/// event is then a durable confirmation and applying it twice only costs an extra generation bump.
/// </para>
/// <para>
/// Consistency: with a shared inner cache the generation bump completes before the mutation returns, so a read issued
/// afterwards on any replica misses (read-after-write). With replica-local caches other replicas converge when the
/// event arrives; until then staleness is bounded by the result cache TTL.
/// </para>
/// </remarks>
public sealed class PropagatingResultCache : IAsyncResultCache
{
    /// <summary>Returned by <see cref="Generation"/> when the backend is unavailable; no write can match it.</summary>
    public const long UnavailableGeneration = -1;

    private readonly IResultCache _inner;
    private readonly IResultCacheInvalidationPublisher _publisher;
    private readonly int _dedupeCapacity;
    private readonly TimeSpan _healInterval;
    private readonly Action<string, Exception>? _onFailure;
    private readonly TimeProvider _time;
    private readonly object _gate = new();
    private readonly HashSet<Guid> _seen = new();
    private readonly Queue<Guid> _seenOrder = new();
    private volatile bool _suspect;
    private DateTimeOffset _nextHeal; // guarded by _gate

    /// <param name="inner">The cache that stores rows and handles.</param>
    /// <param name="publisher">Where invalidations go.</param>
    /// <param name="cacheNamespace">Must equal the engine's <c>ResultCacheNamespace</c>.</param>
    /// <param name="replicaId">Stable per pod/process; null means a random id.</param>
    /// <param name="healInterval">Minimum spacing of automatic retries while suspect; null means one second, zero retries on every operation.</param>
    /// <param name="dedupeCapacity">How many applied event ids are remembered (oldest evicted first).</param>
    /// <param name="onFailure">Receives (operation, exception) for every swallowed failure.</param>
    /// <param name="timeProvider">Clock for heal pacing; null means <see cref="TimeProvider.System"/>.</param>
    public PropagatingResultCache(
        IResultCache inner,
        IResultCacheInvalidationPublisher publisher,
        string cacheNamespace,
        string? replicaId = null,
        TimeSpan? healInterval = null,
        int dedupeCapacity = 4096,
        Action<string, Exception>? onFailure = null,
        TimeProvider? timeProvider = null)
    {
        ArgumentNullException.ThrowIfNull(inner);
        ArgumentNullException.ThrowIfNull(publisher);
        ArgumentException.ThrowIfNullOrWhiteSpace(cacheNamespace);
        if (replicaId is not null) ArgumentException.ThrowIfNullOrWhiteSpace(replicaId);
        if (healInterval is { } h && h < TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(healInterval));
        if (dedupeCapacity <= 0) throw new ArgumentOutOfRangeException(nameof(dedupeCapacity));
        _inner = inner;
        _publisher = publisher;
        Namespace = cacheNamespace;
        ReplicaId = replicaId ?? Guid.NewGuid().ToString("N");
        _healInterval = healInterval ?? TimeSpan.FromSeconds(1);
        _dedupeCapacity = dedupeCapacity;
        _onFailure = onFailure;
        _time = timeProvider ?? TimeProvider.System;
    }

    public string Namespace { get; }
    public string ReplicaId { get; }

    /// <summary>True while the inner cache could not be invalidated; reads miss and nothing is stored.</summary>
    public bool IsSuspect => _suspect;

    public long Generation
    {
        get
        {
            if (!Healthy()) return UnavailableGeneration;
            try { return _inner.Generation; }
            catch (Exception e) when (e is not OutOfMemoryException) { Report("generation", e); return UnavailableGeneration; }
        }
    }

    public bool TryGetResult(string key, out CachedResult result)
    {
        result = null!;
        if (!Healthy()) return false;
        try { return _inner.TryGetResult(key, out result); }
        catch (Exception e) when (e is not OutOfMemoryException) { Report("get", e); result = null!; return false; }
    }

    public bool TrySetResult(string key, ExecutionResult result, TimeSpan ttl, long observedGeneration)
    {
        if (observedGeneration == UnavailableGeneration || !Healthy()) return false;
        try { return _inner.TrySetResult(key, result, ttl, observedGeneration); }
        catch (Exception e) when (e is not OutOfMemoryException) { Report("set", e); return false; }
    }

    /// <inheritdoc />
    public async Task<ResultCacheLookup> LookupAsync(IReadOnlyList<string> keys,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(keys);
        if (Healthy())
        {
            try { return await _inner.LookupBatchAsync(keys, cancellationToken).ConfigureAwait(false); }
            catch (Exception e) when (e is not (OutOfMemoryException or OperationCanceledException)) { Report("get", e); }
        }

        return new ResultCacheLookup(UnavailableGeneration, new CachedResult?[keys.Count]);
    }

    /// <inheritdoc />
    public async Task<int> StoreAsync(IReadOnlyList<ResultCacheEntry> entries, TimeSpan ttl, long observedGeneration,
        CancellationToken cancellationToken = default)
    {
        if (observedGeneration == UnavailableGeneration || !Healthy()) return 0;
        try { return await _inner.StoreBatchAsync(entries, ttl, observedGeneration, cancellationToken).ConfigureAwait(false); }
        catch (Exception e) when (e is not (OutOfMemoryException or OperationCanceledException)) { Report("set", e); return 0; }
    }

    public bool TryGetHandle(string token, out ResultHandle handle)
    {
        handle = null!;
        try { return _inner.TryGetHandle(token, out handle); }
        catch (Exception e) when (e is not OutOfMemoryException) { Report("get-handle", e); handle = null!; return false; }
    }

    public void SetHandle(string token, ResultHandle handle, TimeSpan ttl)
    {
        try { _inner.SetHandle(token, handle, ttl); }
        catch (Exception e) when (e is not OutOfMemoryException) { Report("set-handle", e); }
    }

    /// <summary>Invalidates locally, then announces the invalidation. Never throws.</summary>
    public void InvalidateAll()
    {
        bool applied;
        try
        {
            _inner.InvalidateAll();
            applied = true;
            _suspect = false;
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            _suspect = true;
            applied = false;
            lock (_gate) _nextHeal = _time.GetUtcNow() + _healInterval;
            Report("invalidate", e);
        }

        try
        {
            _publisher.Publish(new ResultCacheInvalidation(Guid.NewGuid(), Namespace, ReplicaId, applied, _time.GetUtcNow()));
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            Report("publish", e);
        }
    }

    /// <summary>
    /// Applies an invalidation received from another replica. Idempotent by event id. Throws when the inner cache
    /// cannot be invalidated so the broker or outbox retries; the id is remembered only after success.
    /// </summary>
    public ResultCacheInvalidationOutcome ApplyRemote(ResultCacheInvalidation invalidation)
    {
        ArgumentNullException.ThrowIfNull(invalidation);
        if (!string.Equals(Namespace, invalidation.Namespace, StringComparison.Ordinal))
            return ResultCacheInvalidationOutcome.IgnoredNamespace;
        if (invalidation.OriginApplied && string.Equals(invalidation.OriginReplicaId, ReplicaId, StringComparison.Ordinal))
            return ResultCacheInvalidationOutcome.IgnoredOwnOrigin;
        lock (_gate)
        {
            if (_seen.Contains(invalidation.EventId)) return ResultCacheInvalidationOutcome.Duplicate;
            _inner.InvalidateAll(); // may throw: not remembered, will be redelivered
            _suspect = false;
            _seen.Add(invalidation.EventId);
            _seenOrder.Enqueue(invalidation.EventId);
            while (_seenOrder.Count > _dedupeCapacity) _seen.Remove(_seenOrder.Dequeue());
            return ResultCacheInvalidationOutcome.Applied;
        }
    }

    /// <summary>True when the inner cache may be consulted; retries a failed invalidation at most once per heal interval.</summary>
    private bool Healthy()
    {
        if (!_suspect) return true;
        lock (_gate)
        {
            if (!_suspect) return true;
            var now = _time.GetUtcNow();
            if (now < _nextHeal) return false;
            _nextHeal = now + _healInterval;
            try
            {
                _inner.InvalidateAll();
                _suspect = false;
                return true;
            }
            catch (Exception e) when (e is not OutOfMemoryException)
            {
                Report("heal", e);
                return false;
            }
        }
    }

    private void Report(string operation, Exception exception)
    {
        if (_onFailure is null) return;
        try { _onFailure(operation, exception); }
        catch (Exception) { /* diagnostics must never fail a request */ }
    }
}
