using System.Collections.Concurrent;
using Foundgine.Core;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Security;
using Foundgine.Core.Semantic.Security.Warrants;

namespace Foundgine.Runtime.Security.Warrants;

/// <summary>
/// Per-process replay store. Entries consumed with an expiry are discarded after the warrant expires plus a small grace
/// for clock skew, so the store stays bounded by the warrants issued within one lifetime. Entries consumed without an
/// expiry are kept for the life of the process.
/// </summary>
public sealed class MemorySecurityWarrantReplayStore : ISecurityWarrantReplayStore
{
    /// <summary>Extra retention after expiry, covering clock skew between the store and the caller that checked the time.</summary>
    internal static readonly TimeSpan RetentionGrace = TimeSpan.FromMinutes(1);

    private const int PurgeInterval = 256;

    private readonly ConcurrentDictionary<string, long> _used = new(StringComparer.Ordinal);
    private readonly TimeProvider _time;
    private int _sincePurge;

    public MemorySecurityWarrantReplayStore() : this(TimeProvider.System)
    {
    }

    public MemorySecurityWarrantReplayStore(TimeProvider timeProvider)
    {
        _time = timeProvider ?? throw new ArgumentNullException(nameof(timeProvider));
    }

    /// <summary>Number of retained entries (diagnostics and tests).</summary>
    public int Count => _used.Count;

    public bool TryConsume(string warrantId, string nonce) =>
        Consume(warrantId, nonce, long.MaxValue);

    public bool TryConsume(string warrantId, string nonce, DateTimeOffset expiresAt) =>
        Consume(warrantId, nonce, RetainUntil(expiresAt));

    private bool Consume(string warrantId, string nonce, long retainUntilMilliseconds)
    {
        PurgeIfDue();
        return _used.TryAdd(warrantId + "\u001f" + nonce, retainUntilMilliseconds);
    }

    private void PurgeIfDue()
    {
        if (Interlocked.Increment(ref _sincePurge) < PurgeInterval)
            return;

        Interlocked.Exchange(ref _sincePurge, 0);
        var now = _time.GetUtcNow().ToUnixTimeMilliseconds();
        foreach (var entry in _used)
        {
            if (entry.Value <= now)
                _used.TryRemove(entry);
        }
    }

    internal static long RetainUntil(DateTimeOffset expiresAt)
    {
        var expiry = expiresAt.ToUnixTimeMilliseconds();
        var grace = (long)RetentionGrace.TotalMilliseconds;
        return expiry > long.MaxValue - grace ? long.MaxValue : expiry + grace;
    }
}

public static class SecurityWarrantReplayGuard
{
    public static void Consume(
        SecurityWarrant warrant,
        ISecurityWarrantReplayStore store,
        DateTimeOffset now)
    {
        ArgumentNullException.ThrowIfNull(warrant);
        ArgumentNullException.ThrowIfNull(store);
        if (!warrant.IsTimeValid(now))
            throw new InvalidOperationException("Security warrant is expired or not yet valid.");
        if (!store.TryConsume(warrant.Id, warrant.Nonce, warrant.ExpiresAt))
            throw new InvalidOperationException("Security warrant nonce has already been consumed.");
    }
}
