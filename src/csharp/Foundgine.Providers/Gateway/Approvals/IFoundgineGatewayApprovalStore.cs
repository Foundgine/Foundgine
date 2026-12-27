using Foundgine.Runtime;

namespace Foundgine.Providers.Gateway.Approvals;

/// <summary>Stores sensitive runtime approvals server-side. Implementations must provide atomic take/revoke semantics.</summary>
public interface IFoundgineGatewayApprovalStore
{
    ValueTask StoreAsync(string handleDigest, MutationPlanApproval approval, string subject, string? tenant,
        DateTimeOffset expiresAt, CancellationToken cancellationToken = default);

    /// <summary>Atomically removes and returns an approval only when owner, tenant and expiry match.</summary>
    ValueTask<MutationPlanApproval?> TakeAsync(string handleDigest, string subject, string? tenant,
        DateTimeOffset now, CancellationToken cancellationToken = default);

    ValueTask<bool> RevokeAsync(string handleDigest, string subject, string? tenant,
        CancellationToken cancellationToken = default);
}

/// <summary>Store contract required for two-person approval.</summary>
public interface ITwoPersonFoundgineGatewayApprovalStore : IFoundgineGatewayApprovalStore
{
    /// <summary>
    /// Atomically removes and returns an approval only when tenant and expiry match and the approval was created by a
    /// subject OTHER than <paramref name="approverSubject"/>. A refused attempt consumes nothing.
    /// </summary>
    ValueTask<MutationPlanApproval?> TakeByAnotherAsync(string handleDigest, string approverSubject, string? tenant,
        DateTimeOffset now, CancellationToken cancellationToken = default);
}
