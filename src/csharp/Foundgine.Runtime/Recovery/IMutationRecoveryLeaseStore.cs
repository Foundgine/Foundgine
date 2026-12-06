namespace Foundgine.Runtime.Recovery;

/// <summary>Opaque, monotonically fenced ownership of one mutation-recovery attempt.</summary>
public sealed record MutationRecoveryLease(string RequestId, string OwnerId, long Epoch, DateTimeOffset ExpiresAt);

/// <summary>
/// Optional capability for ledgers that coordinate recovery across processes. Implementations must use an
/// authoritative shared clock and must fence record updates by owner, epoch and unexpired lease in the same SQL statement.
/// </summary>
public interface IMutationRecoveryLeaseStore
{
    ValueTask<MutationRecoveryLease?> TryAcquireRecoveryLeaseAsync(string requestId, string ownerId, TimeSpan duration, CancellationToken cancellationToken = default);
    ValueTask<MutationRecoveryLease?> TryRenewRecoveryLeaseAsync(MutationRecoveryLease lease, TimeSpan duration, CancellationToken cancellationToken = default);
    ValueTask ReleaseRecoveryLeaseAsync(MutationRecoveryLease lease, CancellationToken cancellationToken = default);
    ValueTask<MutationExecutionRecord?> TryUpdateWithRecoveryLeaseAsync(long expectedVersion, MutationExecutionRecord updated, MutationRecoveryLease lease, CancellationToken cancellationToken = default);
}
