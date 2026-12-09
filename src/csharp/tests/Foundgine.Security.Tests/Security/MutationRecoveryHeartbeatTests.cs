using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Runtime.ControlPlane.AuditLog;
using Foundgine.Runtime.Recovery;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>Continuous lease heartbeat and ownership-loss handling for mutation recovery (parity with the Java tests).</summary>
public sealed class MutationRecoveryHeartbeatTests
{
    private static readonly DateTimeOffset T0 = new(2026, 1, 2, 3, 4, 5, TimeSpan.Zero);

    private sealed class FixedTime(DateTimeOffset now) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => now;
    }

    // Short timings: lease 600 ms, heartbeat every 100 ms, ownership assumed lost 100 ms before expiry.
    private static readonly MutationRecoveryLeaseOptions Fast = new()
    {
        Duration = TimeSpan.FromMilliseconds(600),
        HeartbeatInterval = TimeSpan.FromMilliseconds(100),
        SafetyMargin = TimeSpan.FromMilliseconds(100),
        RetryDelay = TimeSpan.FromMilliseconds(50),
    };

    // Same shape with a much wider ownership window (1.3 s without a renewal before ownership is assumed lost) for the
    // test that must NOT lose ownership: a loaded CI runner can stall the 100 ms heartbeat for hundreds of milliseconds.
    private static readonly MutationRecoveryLeaseOptions Roomy = new()
    {
        Duration = TimeSpan.FromMilliseconds(1500),
        HeartbeatInterval = TimeSpan.FromMilliseconds(100),
        SafetyMargin = TimeSpan.FromMilliseconds(200),
        RetryDelay = TimeSpan.FromMilliseconds(50),
    };

    /// <summary>In-memory ledger with a fenced lease store whose behaviour tests can steer.</summary>
    private sealed class LeaseLedger : IMutationExecutionLedger, IMutationRecoveryLeaseStore
    {
        private readonly InMemoryMutationExecutionLedger _inner = new();
        private readonly object _gate = new();
        private long _epoch;
        private string? _owner;
        private long _expires; // Stopwatch timestamp
        public int Renewals;
        public int FencedUpdates;
        public volatile bool RefuseRenewals;
        public volatile bool FailRenewals;

        private static long Now => System.Diagnostics.Stopwatch.GetTimestamp();
        private static long Ticks(TimeSpan d) => (long)(d.TotalSeconds * System.Diagnostics.Stopwatch.Frequency);

        public ValueTask<MutationRecoveryLease?> TryAcquireRecoveryLeaseAsync(string requestId, string ownerId, TimeSpan duration, CancellationToken ct = default)
        {
            lock (_gate)
            {
                if (_owner is not null && Now < _expires) return ValueTask.FromResult<MutationRecoveryLease?>(null);
                _owner = ownerId; _epoch++; _expires = Now + Ticks(duration);
                return ValueTask.FromResult<MutationRecoveryLease?>(new(requestId, ownerId, _epoch, DateTimeOffset.UtcNow + duration));
            }
        }

        public ValueTask<MutationRecoveryLease?> TryRenewRecoveryLeaseAsync(MutationRecoveryLease lease, TimeSpan duration, CancellationToken ct = default)
        {
            Interlocked.Increment(ref Renewals);
            if (FailRenewals) throw new InvalidOperationException("ledger unreachable");
            lock (_gate)
            {
                if (RefuseRenewals || lease.OwnerId != _owner || lease.Epoch != _epoch || Now >= _expires)
                    return ValueTask.FromResult<MutationRecoveryLease?>(null);
                _expires = Now + Ticks(duration);
                return ValueTask.FromResult<MutationRecoveryLease?>(lease with { ExpiresAt = DateTimeOffset.UtcNow + duration });
            }
        }

        public ValueTask ReleaseRecoveryLeaseAsync(MutationRecoveryLease lease, CancellationToken ct = default)
        {
            lock (_gate) { if (lease.OwnerId == _owner && lease.Epoch == _epoch) _expires = Now; }
            return ValueTask.CompletedTask;
        }

        public ValueTask<MutationExecutionRecord?> TryUpdateWithRecoveryLeaseAsync(long expectedVersion, MutationExecutionRecord updated, MutationRecoveryLease lease, CancellationToken ct = default)
        {
            lock (_gate)
            {
                // The same fence the PostgreSQL ledger applies in SQL: owner, epoch and unexpired lease.
                if (lease.OwnerId != _owner || lease.Epoch != _epoch || Now >= _expires)
                    return ValueTask.FromResult<MutationExecutionRecord?>(null);
            }
            Interlocked.Increment(ref FencedUpdates);
            return _inner.TryUpdateAsync(expectedVersion, updated, ct);
        }

        public ValueTask<MutationLedgerCreateResult> TryCreateAsync(MutationExecutionRecord record, CancellationToken ct = default) => _inner.TryCreateAsync(record, ct);
        public ValueTask<MutationExecutionRecord?> TryUpdateAsync(long expectedVersion, MutationExecutionRecord updated, CancellationToken ct = default) => _inner.TryUpdateAsync(expectedVersion, updated, ct);
        public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string key, CancellationToken ct = default) => _inner.FindAsync(tenant, subject, key, ct);
        public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string key, string? semanticVersion, string? contractFingerprint, CancellationToken ct = default)
            => _inner.FindAsync(tenant, subject, key, semanticVersion, contractFingerprint, ct);
        public ValueTask<MutationExecutionRecord?> FindByRequestIdAsync(string requestId, CancellationToken ct = default) => _inner.FindByRequestIdAsync(requestId, ct);
        public ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken ct = default) => _inner.ListUnresolvedAsync(limit, ct);
    }

    private sealed class Reconciler(Func<CancellationToken, Task<MutationReconciliationVerdict>> answer) : IMutationReconciler
    {
        public async ValueTask<MutationReconciliationVerdict> ReconcileAsync(MutationReconciliationQuery query, CancellationToken cancellationToken = default)
            => await answer(cancellationToken);
    }

    private static MutationExecutionRecord Started(string key)
    {
        var receipt = new ExecutionReceipt("r-1", "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
            T0, T0, [1], ["write"], "pending", CorrelationId: "corr-1");
        return new MutationExecutionRecord("t", "s", key, "r-1", "plan", "corr-1", MutationExecutionState.Started, 1,
            0, T0, T0, T0.AddSeconds(60), receipt, [], false, null);
    }

    private static async Task<LeaseLedger> Seeded()
    {
        var ledger = new LeaseLedger();
        await ledger.TryCreateAsync(Started("k1"));
        return ledger;
    }

    private static MutationRecovery Recovery(LeaseLedger ledger, IMutationReconciler r, MutationRecoveryLeaseOptions? options = null)
        => new(ledger, r, new InMemoryAuditLog(), new FixedTime(T0.AddHours(1)), options ?? Fast);

    [Fact]
    public async Task LeaseIsHeldContinuouslyThroughALongProviderReconciliation()
    {
        var ledger = await Seeded();
        // Takes longer than the lease duration (2.5 s vs 1.5 s); without a heartbeat the fenced settlement would be refused.
        var report = await Recovery(ledger, new Reconciler(async ct =>
        {
            await Task.Delay(2500, ct);
            return MutationReconciliationVerdict.NotApplied("tombstoned");
        }), Roomy).ReconcileAsync("t", "s", "k1");
        Assert.Equal(MutationReconciliationOutcome.Aborted, report.Outcome);
        Assert.True(Volatile.Read(ref ledger.Renewals) >= 5);
        Assert.True(Volatile.Read(ref ledger.FencedUpdates) >= 2);
    }

    [Fact]
    public async Task LostOwnershipCancelsTheProviderCallAndNeverSettles()
    {
        var ledger = await Seeded();
        var cancelled = new TaskCompletionSource();
        var report = await Recovery(ledger, new Reconciler(async ct =>
        {
            ledger.RefuseRenewals = true; // another worker took over while the provider is working
            try { await Task.Delay(10_000, ct); }
            catch (OperationCanceledException) { cancelled.SetResult(); throw; }
            return MutationReconciliationVerdict.Applied("evidence");
        })).ReconcileAsync("t", "s", "k1");

        Assert.Equal(MutationReconciliationOutcome.InProgress, report.Outcome);
        Assert.Equal(MutationRecovery.OwnershipLostDetail, report.Detail);
        await cancelled.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.Equal(MutationExecutionState.InDoubt, (await ledger.FindAsync("t", "s", "k1"))!.State);
    }

    [Fact]
    public async Task AVerdictThatArrivesAfterOwnershipWasLostIsDiscarded()
    {
        var ledger = await Seeded();
        var report = await Recovery(ledger, new Reconciler(async _ =>
        {
            ledger.RefuseRenewals = true;
            await Task.Delay(800); // ignores cancellation and still answers "applied"
            return MutationReconciliationVerdict.Applied("evidence");
        })).ReconcileAsync("t", "s", "k1");
        Assert.Equal(MutationReconciliationOutcome.InProgress, report.Outcome);
        Assert.Equal(MutationExecutionState.InDoubt, (await ledger.FindAsync("t", "s", "k1"))!.State);
    }

    [Fact]
    public async Task UnreachableLedgerEndsOwnershipOnceTheValidityWindowPasses()
    {
        var ledger = await Seeded();
        var report = await Recovery(ledger, new Reconciler(async ct =>
        {
            ledger.FailRenewals = true; // renewals throw: ownership cannot be proven
            await Task.Delay(5_000, ct);
            return MutationReconciliationVerdict.Applied("evidence");
        })).ReconcileAsync("t", "s", "k1");
        Assert.Equal(MutationReconciliationOutcome.InProgress, report.Outcome);
        Assert.Equal(MutationRecovery.OwnershipLostDetail, report.Detail);
    }

    [Fact]
    public async Task ASecondWorkerCannotAcquireWhileTheHeartbeatKeepsTheLease()
    {
        var ledger = await Seeded();
        var competing = true;
        var report = await Recovery(ledger, new Reconciler(async ct =>
        {
            await Task.Delay(900, ct); // longer than the lease duration
            competing = await ledger.TryAcquireRecoveryLeaseAsync("r-1", "other", TimeSpan.FromMilliseconds(600), ct) is not null;
            return MutationReconciliationVerdict.NotApplied("tombstoned");
        })).ReconcileAsync("t", "s", "k1");
        Assert.Equal(MutationReconciliationOutcome.Aborted, report.Outcome);
        Assert.False(competing);
    }

    [Fact]
    public async Task HeartbeatStopsAfterDispose()
    {
        var ledger = await Seeded();
        var lease = (await ledger.TryAcquireRecoveryLeaseAsync("r-1", "me", Fast.Duration))!;
        var hb = new MutationRecoveryLeaseHeartbeat(ledger, lease, Fast);
        hb.Start();
        await Task.Delay(350);
        await hb.DisposeAsync();
        var after = Volatile.Read(ref ledger.Renewals);
        await Task.Delay(300);
        Assert.Equal(after, Volatile.Read(ref ledger.Renewals));
        Assert.True(after >= 2);
    }

    [Fact]
    public void InvalidTimingIsRejected()
    {
        var bad = new MutationRecoveryLeaseOptions { Duration = TimeSpan.FromSeconds(1), HeartbeatInterval = TimeSpan.FromSeconds(1), SafetyMargin = TimeSpan.FromMilliseconds(100) };
        Assert.Throws<ArgumentException>(() => bad.Validate());
    }
}
