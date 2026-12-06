namespace Foundgine.Runtime.Semantics;

/// <summary>Single-process reference coordinator. Use a shared provider for multi-replica deployments.</summary>
public sealed class InMemoryFoundgineVersionLifecycleCoordinator : IFoundgineVersionLifecycleCoordinator
{
    private sealed record Lease(DateTimeOffset ExpiresAt, long Epoch);
    private sealed class Entry { public FoundgineModelLifecycleState State = FoundgineModelLifecycleState.Active; public long Epoch = 1; public readonly Dictionary<string, Lease> Leases = new(StringComparer.Ordinal); }
    private readonly object _gate = new();
    private readonly Dictionary<string, Entry> _entries = new(StringComparer.OrdinalIgnoreCase);
    private readonly TimeProvider _clock;
    public InMemoryFoundgineVersionLifecycleCoordinator(IEnumerable<string> versions, TimeProvider? clock = null)
    { _clock = clock ?? TimeProvider.System; foreach (var version in versions) _entries.Add(version, new Entry()); }
    public FoundgineVersionLifecycleSnapshot GetSnapshot(string version) { lock (_gate) { var e = Get(version); Prune(e); return new(e.State, e.Epoch, e.Leases.Count); } }
    public long AcquireLease(string version, string leaseId, TimeSpan leaseDuration)
    { ValidateLease(leaseId, leaseDuration); lock (_gate) { var e = Get(version); Prune(e); if (e.State != FoundgineModelLifecycleState.Active) throw new InvalidOperationException($"Version '{version}' is {e.State} and cannot admit executions."); if (e.Leases.ContainsKey(leaseId)) throw new InvalidOperationException("Lease identifier is already in use."); e.Leases.Add(leaseId, new Lease(_clock.GetUtcNow() + leaseDuration, e.Epoch)); return e.Epoch; } }
    public bool RenewLease(string version, string leaseId, long fencingEpoch, TimeSpan leaseDuration)
    { ValidateLease(leaseId, leaseDuration); lock (_gate) { var e = Get(version); Prune(e); if (e.State == FoundgineModelLifecycleState.Retired || !e.Leases.TryGetValue(leaseId, out var lease) || lease.Epoch != fencingEpoch) return false; e.Leases[leaseId] = lease with { ExpiresAt = _clock.GetUtcNow() + leaseDuration }; return true; } }
    public void ReleaseLease(string version, string leaseId, long fencingEpoch)
    { lock (_gate) { var e = Get(version); if (e.Leases.TryGetValue(leaseId, out var lease) && lease.Epoch == fencingEpoch) e.Leases.Remove(leaseId); } }
    public long BeginRetirement(string version)
    { lock (_gate) { var e = Get(version); if (e.State == FoundgineModelLifecycleState.Retired) return e.Epoch; if (e.State == FoundgineModelLifecycleState.Active) { e.State = FoundgineModelLifecycleState.Retiring; checked { e.Epoch++; } } return e.Epoch; } }
    public void CompleteRetirement(string version, long fencingEpoch)
    { lock (_gate) { var e = Get(version); Prune(e); if (e.State == FoundgineModelLifecycleState.Retired) return; if (e.State != FoundgineModelLifecycleState.Retiring || e.Epoch != fencingEpoch) throw new InvalidOperationException("Lifecycle state or fencing epoch changed during retirement."); if (e.Leases.Count != 0) throw new InvalidOperationException($"Version '{version}' still has {e.Leases.Count} distributed lease(s)."); e.State = FoundgineModelLifecycleState.Retired; } }
    private Entry Get(string version) => _entries.TryGetValue(version, out var e) ? e : throw new KeyNotFoundException($"Unknown version '{version}'.");
    private void Prune(Entry e) { var now = _clock.GetUtcNow(); foreach (var id in e.Leases.Where(x => x.Value.ExpiresAt <= now).Select(x => x.Key).ToArray()) e.Leases.Remove(id); }
    private static void ValidateLease(string id, TimeSpan duration) { if (string.IsNullOrWhiteSpace(id)) throw new ArgumentException("Lease identifier is required.", nameof(id)); if (duration <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(duration)); }
}
