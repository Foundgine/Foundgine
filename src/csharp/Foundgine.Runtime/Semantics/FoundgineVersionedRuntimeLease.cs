namespace Foundgine.Runtime.Semantics;

/// <summary>Holds an admitted version execution until disposed.</summary>
public sealed class FoundgineVersionedRuntimeLease : IDisposable
{
    private Action? _release;
    private readonly Func<bool>? _renew;
    public long FencingEpoch { get; }
    public string LeaseId { get; }
    internal FoundgineVersionedRuntimeLease(Foundgine.Runtime.IFoundgine engine, string leaseId, Action release, long fencingEpoch = 0, Func<bool>? renew = null)
    { Engine = engine; LeaseId = leaseId; _release = release; FencingEpoch = fencingEpoch; _renew = renew; }
    public Foundgine.Runtime.IFoundgine Engine { get; }
    /// <summary>Renews a distributed lease. Returns false when the lease was lost or fenced.</summary>
    public bool Renew() => _renew?.Invoke() ?? true;
    public void Dispose() => Interlocked.Exchange(ref _release, null)?.Invoke();
}
