namespace Foundgine.Runtime.Semantics;

/// <summary>Coordinates version admission and execution leases across runtime instances.</summary>
/// <remarks>Implementations must make each operation atomic across the deployment. Lease expiry must use the provider's
/// authoritative clock, and all failures must fail closed. Fencing epochs increase on every retirement transition.</remarks>
public interface IFoundgineVersionLifecycleCoordinator
{
    FoundgineVersionLifecycleSnapshot GetSnapshot(string version);
    long AcquireLease(string version, string leaseId, TimeSpan leaseDuration);
    bool RenewLease(string version, string leaseId, long fencingEpoch, TimeSpan leaseDuration);
    void ReleaseLease(string version, string leaseId, long fencingEpoch);
    long BeginRetirement(string version);
    void CompleteRetirement(string version, long fencingEpoch);
}
