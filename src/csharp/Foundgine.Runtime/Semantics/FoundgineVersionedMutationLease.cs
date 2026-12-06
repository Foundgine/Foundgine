namespace Foundgine.Runtime.Semantics;

/// <summary>Holds a version's mutation engine and lifecycle admission until disposed.</summary>
public sealed class FoundgineVersionedMutationLease : IDisposable
{
    private FoundgineVersionedRuntimeLease? _runtimeLease;
    private readonly string _version;
    internal FoundgineVersionedMutationLease(Foundgine.Runtime.IFoundgineMutations engine, FoundgineVersionedRuntimeLease runtimeLease, string version)
    { Engine = engine; _runtimeLease = runtimeLease; _version = version; }
    public Foundgine.Runtime.IFoundgineMutations Engine { get; }

    /// <summary>Adds the version, fencing epoch, and opaque distributed lease identifier to the mutation execution context.</summary>
    public Foundgine.Core.Execution.ExecutionContext CreateExecutionContext(Foundgine.Core.Execution.ExecutionContext? context = null)
    {
        var lease = _runtimeLease ?? throw new ObjectDisposedException(nameof(FoundgineVersionedMutationLease));
        if (lease.FencingEpoch <= 0)
            throw new InvalidOperationException("A distributed lifecycle coordinator is required to issue a mutation fencing token.");
        if (!lease.Renew()) throw new InvalidOperationException("Version lifecycle lease was lost or fenced.");
        return (context ?? new Foundgine.Core.Execution.ExecutionContext()).WithValues(
            new Dictionary<string, object?>
            {
                [Foundgine.Core.Execution.ExecutionContext.VersionFenceVersionKey] = _version,
                [Foundgine.Core.Execution.ExecutionContext.VersionFenceEpochKey] = lease.FencingEpoch,
                [Foundgine.Core.Execution.ExecutionContext.VersionFenceLeaseIdKey] = lease.LeaseId
            });
    }
    public void Dispose() => Interlocked.Exchange(ref _runtimeLease, null)?.Dispose();
}
