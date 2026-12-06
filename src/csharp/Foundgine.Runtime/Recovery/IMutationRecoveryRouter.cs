namespace Foundgine.Runtime.Recovery;

/// <summary>The engine that may reconcile one record, plus whatever must stay held while it does (for example a version lease).</summary>
public sealed class MutationRecoveryRoute : IDisposable
{
    private IDisposable? _scope;

    public MutationRecoveryRoute(MutationRecovery recovery, IDisposable? scope = null)
    {
        Recovery = recovery ?? throw new ArgumentNullException(nameof(recovery));
        _scope = scope;
    }

    public MutationRecovery Recovery { get; }

    public void Dispose() => Interlocked.Exchange(ref _scope, null)?.Dispose();
}

/// <summary>
/// Decides which mutation engine reconciles which unresolved execution. A record must only be reconciled by the engine
/// (provider, reconciler, authorization) of the model version that wrote it: asking another version's provider whether
/// the mutation was applied can answer "not applied" for a mutation that was, and the key would then be retried.
/// </summary>
public interface IMutationRecoveryRouter
{
    /// <summary>Unresolved executions of every version sharing the ledger, oldest first.</summary>
    ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken cancellationToken = default);

    /// <summary>The engine for this record, or null when none may reconcile it (unknown, retired or changed version).
    /// The caller disposes the route after reconciling.</summary>
    MutationRecoveryRoute? Route(MutationExecutionRecord record);
}

/// <summary>The host-level case: one engine reconciles everything in its ledger.</summary>
public sealed class SingleEngineMutationRecoveryRouter(MutationRecovery recovery) : IMutationRecoveryRouter
{
    private readonly MutationRecovery _recovery = recovery ?? throw new ArgumentNullException(nameof(recovery));

    public ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken cancellationToken = default)
        => _recovery.ListUnresolvedAsync(limit, cancellationToken);

    public MutationRecoveryRoute? Route(MutationExecutionRecord record) => new(_recovery);
}
