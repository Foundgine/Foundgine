using Foundgine.Runtime.Recovery;

namespace Foundgine.Runtime.Semantics;

/// <summary>
/// Routes each unresolved execution to the mutation engine of the model version that recorded it. A record is routed
/// only when its semantic version names a registered, ACTIVE version whose current contract fingerprint equals the
/// recorded one, and the version's engine has an execution ledger. The version lease is held while the record is
/// reconciled, so retirement cannot dispose the engine mid-reconciliation. Anything else is left unresolved for the
/// worker to report (never reconciled by another version's provider).
/// </summary>
/// <remarks>All version engines share the ledger configured on the host, so listing goes through whichever active
/// version has one.</remarks>
public sealed class FoundgineVersionedMutationRecoveryRouter : IMutationRecoveryRouter
{
    private readonly IFoundgineVersionedMutationCatalog _catalog;
    private readonly IFoundgineModelCatalog _models;

    public FoundgineVersionedMutationRecoveryRouter(IFoundgineVersionedMutationCatalog catalog, IFoundgineModelCatalog models)
    {
        _catalog = catalog ?? throw new ArgumentNullException(nameof(catalog));
        _models = models ?? throw new ArgumentNullException(nameof(models));
    }

    public ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken cancellationToken = default)
    {
        foreach (var label in _models.Labels.OrderBy(l => string.Equals(l, _models.DefaultLabel, StringComparison.OrdinalIgnoreCase) ? 0 : 1).ThenBy(l => l, StringComparer.Ordinal))
        {
            MutationRecovery? recovery;
            try { recovery = _models.Get(label).MutationProvider is null ? null : _catalog.Get(label).Recovery; }
            catch (Exception e) when (e is InvalidOperationException or KeyNotFoundException or ArgumentException) { continue; }
            if (recovery is not null) return recovery.ListUnresolvedAsync(limit, cancellationToken);
        }
        throw new InvalidOperationException(
            "No active model version has a mutation execution ledger, so unresolved executions cannot be listed.");
    }

    public MutationRecoveryRoute? Route(MutationExecutionRecord record)
    {
        ArgumentNullException.ThrowIfNull(record);
        if (string.IsNullOrEmpty(record.SemanticVersion) || string.IsNullOrEmpty(record.ContractFingerprint)) return null;
        FoundgineModelRegistration registration;
        try { registration = _models.Get(record.SemanticVersion); }
        catch (Exception e) when (e is InvalidOperationException or KeyNotFoundException or ArgumentException) { return null; }
        if (!string.Equals(registration.Model.ContractFingerprint, record.ContractFingerprint, StringComparison.Ordinal)) return null;

        FoundgineVersionedMutationLease lease;
        try { lease = _catalog.Acquire(registration.Label); }
        catch (Exception e) when (e is InvalidOperationException or KeyNotFoundException or ArgumentException) { return null; } // retired, draining or unconfigured
        if (lease.Engine.Recovery is not { } recovery) { lease.Dispose(); return null; }
        return new MutationRecoveryRoute(recovery, lease);
    }
}
