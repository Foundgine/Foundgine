using Foundgine.Runtime;

namespace Foundgine.Providers.Gateway.Approvals;

public enum FoundgineGatewayExportState { Pending, Approved, Rejected, Revoked, Consumed }

/// <summary>Server-side state of one export request. It never holds the requester's warrant.</summary>
public sealed record FoundgineGatewayExportApproval(
    string HandleDigest, string ExportId, PlanApproval Plan, string RequestedBy, string? Tenant,
    DateTimeOffset ExpiresAt, FoundgineGatewayExportState State = FoundgineGatewayExportState.Pending,
    string? ApprovedBy = null, DateTimeOffset? ApprovedAt = null, long Version = 0);

/// <summary>
/// Export approval storage. A state change and its evidence must commit in one transaction, and evidence is
/// append-only.
/// </summary>
public interface IFoundgineGatewayExportApprovalStore
{
    ValueTask CreateAsync(FoundgineGatewayExportApproval approval, FoundgineGatewayApprovalEvidence evidence,
        CancellationToken cancellationToken = default);

    ValueTask<FoundgineGatewayExportApproval?> FindAsync(string handleDigest,
        CancellationToken cancellationToken = default);

    /// <summary>
    /// Compare-and-swap: replaces the record and appends the evidence only if the stored version still equals
    /// <paramref name="expectedVersion"/>. Returns false, writing nothing, otherwise.
    /// </summary>
    ValueTask<bool> TryUpdateAsync(long expectedVersion, FoundgineGatewayExportApproval next,
        FoundgineGatewayApprovalEvidence evidence, CancellationToken cancellationToken = default);

    ValueTask AppendEvidenceAsync(FoundgineGatewayApprovalEvidence evidence,
        CancellationToken cancellationToken = default);
}

/// <summary>Single-process development store. Not durable, not shared across replicas.</summary>
public sealed class InMemoryFoundgineGatewayExportApprovalStore : IFoundgineGatewayExportApprovalStore
{
    private readonly object _lock = new();
    private readonly Dictionary<string, FoundgineGatewayExportApproval> _entries = new(StringComparer.Ordinal);
    private readonly List<FoundgineGatewayApprovalEvidence> _evidence = [];

    /// <summary>Development-only evidence view; this is not durable audit storage.</summary>
    public IReadOnlyList<FoundgineGatewayApprovalEvidence> Evidence { get { lock (_lock) return _evidence.ToArray(); } }

    public ValueTask CreateAsync(FoundgineGatewayExportApproval approval, FoundgineGatewayApprovalEvidence evidence,
        CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        lock (_lock)
        {
            if (!_entries.TryAdd(approval.HandleDigest, approval))
                throw new InvalidOperationException("Export approval handle collision.");
            _evidence.Add(evidence);
        }
        return ValueTask.CompletedTask;
    }

    public ValueTask<FoundgineGatewayExportApproval?> FindAsync(string handleDigest,
        CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        lock (_lock) return ValueTask.FromResult(_entries.GetValueOrDefault(handleDigest));
    }

    public ValueTask<bool> TryUpdateAsync(long expectedVersion, FoundgineGatewayExportApproval next,
        FoundgineGatewayApprovalEvidence evidence, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        lock (_lock)
        {
            if (!_entries.TryGetValue(next.HandleDigest, out var current) || current.Version != expectedVersion)
                return ValueTask.FromResult(false);
            _entries[next.HandleDigest] = next;
            _evidence.Add(evidence);
        }
        return ValueTask.FromResult(true);
    }

    public ValueTask AppendEvidenceAsync(FoundgineGatewayApprovalEvidence evidence,
        CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        lock (_lock) _evidence.Add(evidence);
        return ValueTask.CompletedTask;
    }
}
