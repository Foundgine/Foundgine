using System.Collections.Concurrent;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Runtime.ControlPlane.AuditLog;
using Foundgine.Runtime.Recovery;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>
/// Failure injection for distributed recovery (parity with the Java PostgresMutationRecoveryFailureInjectionTest):
/// a ledger outage, a replica that dies holding a lease, a flaky provider across several replicas, and worker
/// shutdown. These run against an in-memory ledger that applies the same fence as the PostgreSQL one (owner, epoch and
/// unexpired lease, per request), so they check the recovery logic, not the SQL.
/// </summary>
public sealed class MutationRecoveryFailureInjectionTests
{
    private static readonly MutationRecoveryLeaseOptions Fast = new()
    {
        Duration = TimeSpan.FromMilliseconds(1500),
        HeartbeatInterval = TimeSpan.FromMilliseconds(300),
        SafetyMargin = TimeSpan.FromMilliseconds(300),
        RetryDelay = TimeSpan.FromMilliseconds(100),
    };

    /// <summary>In-memory ledger with a per-request fenced lease store, an outage switch and a settlement counter.</summary>
    private sealed class FencedLedger : IMutationExecutionLedger, IMutationRecoveryLeaseStore
    {
        private readonly InMemoryMutationExecutionLedger _inner = new();
        private readonly object _gate = new();
        private readonly Dictionary<string, (string Owner, long Epoch, long Expires)> _leases = [];

        /// <summary>Fenced updates that settled a record as aborted, by idempotency key.</summary>
        public readonly ConcurrentDictionary<string, int> Settled = new();

        public volatile bool Down;

        private static long Now => System.Diagnostics.Stopwatch.GetTimestamp();
        private static long Ticks(TimeSpan d) => (long)(d.TotalSeconds * System.Diagnostics.Stopwatch.Frequency);
        private void ThrowIfDown() { if (Down) throw new InvalidOperationException("simulated ledger outage"); }

        public long Epoch(string requestId) { lock (_gate) return _leases.TryGetValue(requestId, out var l) ? l.Epoch : -1; }
        public bool LeaseExpired(string requestId) { lock (_gate) return !_leases.TryGetValue(requestId, out var l) || Now >= l.Expires; }

        public ValueTask<MutationRecoveryLease?> TryAcquireRecoveryLeaseAsync(string requestId, string ownerId, TimeSpan duration, CancellationToken ct = default)
        {
            ThrowIfDown();
            lock (_gate)
            {
                var exists = _leases.TryGetValue(requestId, out var l);
                if (exists && Now < l.Expires) return ValueTask.FromResult<MutationRecoveryLease?>(null);
                var epoch = (exists ? l.Epoch : 0) + 1;
                _leases[requestId] = (ownerId, epoch, Now + Ticks(duration));
                return ValueTask.FromResult<MutationRecoveryLease?>(new(requestId, ownerId, epoch, DateTimeOffset.UtcNow + duration));
            }
        }

        public ValueTask<MutationRecoveryLease?> TryRenewRecoveryLeaseAsync(MutationRecoveryLease lease, TimeSpan duration, CancellationToken ct = default)
        {
            ThrowIfDown();
            lock (_gate)
            {
                if (!_leases.TryGetValue(lease.RequestId, out var l) || l.Owner != lease.OwnerId || l.Epoch != lease.Epoch || Now >= l.Expires)
                    return ValueTask.FromResult<MutationRecoveryLease?>(null);
                _leases[lease.RequestId] = l with { Expires = Now + Ticks(duration) };
                return ValueTask.FromResult<MutationRecoveryLease?>(lease with { ExpiresAt = DateTimeOffset.UtcNow + duration });
            }
        }

        public ValueTask ReleaseRecoveryLeaseAsync(MutationRecoveryLease lease, CancellationToken ct = default)
        {
            ThrowIfDown();
            lock (_gate)
            {
                if (_leases.TryGetValue(lease.RequestId, out var l) && l.Owner == lease.OwnerId && l.Epoch == lease.Epoch)
                    _leases[lease.RequestId] = l with { Expires = Now };
            }
            return ValueTask.CompletedTask;
        }

        public ValueTask<MutationExecutionRecord?> TryUpdateWithRecoveryLeaseAsync(long expectedVersion, MutationExecutionRecord updated, MutationRecoveryLease lease, CancellationToken ct = default)
        {
            ThrowIfDown();
            lock (_gate)
            {
                // The fence the PostgreSQL ledger applies in one statement: owner, epoch and unexpired lease.
                if (!_leases.TryGetValue(lease.RequestId, out var l) || l.Owner != lease.OwnerId || l.Epoch != lease.Epoch || Now >= l.Expires)
                    return ValueTask.FromResult<MutationExecutionRecord?>(null);
                var stored = _inner.TryUpdateAsync(expectedVersion, updated, ct).AsTask().GetAwaiter().GetResult();
                if (stored is not null && updated.State == MutationExecutionState.Aborted)
                    Settled.AddOrUpdate(updated.IdempotencyKey, 1, (_, n) => n + 1);
                return ValueTask.FromResult(stored);
            }
        }

        public ValueTask<MutationLedgerCreateResult> TryCreateAsync(MutationExecutionRecord record, CancellationToken ct = default) { ThrowIfDown(); return _inner.TryCreateAsync(record, ct); }
        public ValueTask<MutationExecutionRecord?> TryUpdateAsync(long expectedVersion, MutationExecutionRecord updated, CancellationToken ct = default) { ThrowIfDown(); return _inner.TryUpdateAsync(expectedVersion, updated, ct); }
        public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string key, CancellationToken ct = default) { ThrowIfDown(); return _inner.FindAsync(tenant, subject, key, ct); }
        public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string key, string? semanticVersion, string? contractFingerprint, CancellationToken ct = default)
        { ThrowIfDown(); return _inner.FindAsync(tenant, subject, key, semanticVersion, contractFingerprint, ct); }
        public ValueTask<MutationExecutionRecord?> FindByRequestIdAsync(string requestId, CancellationToken ct = default) { ThrowIfDown(); return _inner.FindByRequestIdAsync(requestId, ct); }
        public ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken ct = default) { ThrowIfDown(); return _inner.ListUnresolvedAsync(limit, ct); }
    }

    private sealed class Reconciler(Func<MutationReconciliationQuery, CancellationToken, Task<MutationReconciliationVerdict>> answer) : IMutationReconciler
    {
        public async ValueTask<MutationReconciliationVerdict> ReconcileAsync(MutationReconciliationQuery query, CancellationToken cancellationToken = default)
            => await answer(query, cancellationToken);
    }

    private static MutationExecutionRecord Abandoned(string key)
    {
        var now = DateTimeOffset.UtcNow;
        var requestId = "req-" + Guid.NewGuid().ToString("N");
        var receipt = new ExecutionReceipt(requestId, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
            now.AddSeconds(-120), now.AddSeconds(-120), [1], ["write"], "pending", CorrelationId: "corr-" + key);
        return new MutationExecutionRecord("t", "s", key, requestId, "plan", "corr-" + key, MutationExecutionState.Started, 1, 0,
            now.AddSeconds(-120), now.AddSeconds(-120), now.AddSeconds(-60), receipt, [], false, null);
    }

    private static string NewKey() => "fi-" + Guid.NewGuid().ToString("N");

    private static MutationRecovery Recovery(IMutationExecutionLedger ledger, IMutationReconciler reconciler)
        => new(ledger, reconciler, new InMemoryAuditLog(), TimeProvider.System, Fast);

    private static async Task<bool> Eventually(Func<Task<bool>> condition, TimeSpan timeout)
    {
        var deadline = DateTime.UtcNow + timeout;
        while (DateTime.UtcNow < deadline)
        {
            if (await condition()) return true;
            await Task.Delay(50);
        }
        return await condition();
    }

    [Fact]
    public async Task A_ledger_outage_during_the_provider_call_ends_ownership_and_a_later_owner_settles()
    {
        var ledger = new FencedLedger();
        var rec = Abandoned(NewKey());
        await ledger.TryCreateAsync(rec);
        var canceled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

        var first = await Recovery(ledger, new Reconciler(async (_, ct) =>
        {
            ledger.Down = true; // the heartbeat can no longer renew
            try { await Task.Delay(10_000, ct); }
            catch (OperationCanceledException) { canceled.TrySetResult(); }
            return MutationReconciliationVerdict.Applied("late evidence");
        })).ReconcileAsync("t", "s", rec.IdempotencyKey);
        ledger.Down = false;

        Assert.Equal(MutationReconciliationOutcome.InProgress, first.Outcome);
        Assert.Equal(MutationRecovery.OwnershipLostDetail, first.Detail);
#pragma warning disable xUnit1031
        Assert.True(canceled.Task.Wait(TimeSpan.FromSeconds(3)), "the provider call must be stopped when ownership cannot be proven");
#pragma warning restore xUnit1031
        Assert.NotEqual(MutationExecutionState.Committed, (await ledger.FindByRequestIdAsync(rec.RequestId))!.State);

        // The ledger is back. Once the old lease has run out, another worker takes over with a higher epoch.
        var calls = 0;
        var second = Recovery(ledger, new Reconciler((_, _) =>
        {
            Interlocked.Increment(ref calls);
            return Task.FromResult(MutationReconciliationVerdict.NotApplied("tombstoned"));
        }));
        MutationReconciliationReport? report = null;
        await Eventually(async () =>
        {
            report = await second.ReconcileAsync("t", "s", rec.IdempotencyKey);
            return report.Outcome != MutationReconciliationOutcome.InProgress;
        }, TimeSpan.FromSeconds(10));

        Assert.Equal(MutationReconciliationOutcome.Aborted, report!.Outcome);
        Assert.Equal(1, calls);
        Assert.True(ledger.Epoch(rec.RequestId) >= 2, "the takeover used a higher fencing epoch");
    }

    [Fact]
    public async Task A_replica_that_dies_holding_the_lease_blocks_others_only_until_it_expires()
    {
        var ledger = new FencedLedger();
        var rec = Abandoned(NewKey());
        await ledger.TryCreateAsync(rec);
        // A replica acquired the lease and then died: it never renews and never releases.
        Assert.True(await ledger.TryAcquireRecoveryLeaseAsync(rec.RequestId, "dead-replica", TimeSpan.FromMilliseconds(1200)) is not null);

        var calls = 0;
        var survivor = Recovery(ledger, new Reconciler((_, _) =>
        {
            Interlocked.Increment(ref calls);
            return Task.FromResult(MutationReconciliationVerdict.NotApplied("tombstoned"));
        }));
        var blocked = await survivor.ReconcileAsync("t", "s", rec.IdempotencyKey);
        Assert.Equal(MutationReconciliationOutcome.InProgress, blocked.Outcome);
        Assert.Equal(0, calls);

        await Task.Delay(1400);
        var report = await survivor.ReconcileAsync("t", "s", rec.IdempotencyKey);
        Assert.Equal(MutationReconciliationOutcome.Aborted, report.Outcome);
        Assert.Equal(1, calls);
        Assert.Equal(2L, ledger.Epoch(rec.RequestId));
    }

    [Fact]
    public async Task Several_replicas_with_a_flaky_provider_eventually_settle_everything_exactly_once()
    {
        var ledger = new FencedLedger();
        var keys = new HashSet<string>();
        for (var i = 0; i < 40; i++)
        {
            var rec = Abandoned(NewKey());
            await ledger.TryCreateAsync(rec);
            keys.Add(rec.IdempotencyKey);
        }
        var random = new Random(42);
        var running = new ConcurrentDictionary<string, int>();
        var overlap = 0;
        var flaky = new Reconciler(async (q, ct) =>
        {
            if (!keys.Contains(q.IdempotencyKey)) return MutationReconciliationVerdict.Unknown("not ours");
            if (running.AddOrUpdate(q.IdempotencyKey, 1, (_, n) => n + 1) > 1) Interlocked.Exchange(ref overlap, 1);
            try
            {
                int roll;
                lock (random) roll = random.Next(100);
                await Task.Delay(20, ct);
                if (roll < 25) throw new TimeoutException("provider timeout");
                if (roll < 45) return MutationReconciliationVerdict.Unknown("not yet visible");
                return MutationReconciliationVerdict.NotApplied("tombstoned");
            }
            finally { running.AddOrUpdate(q.IdempotencyKey, 0, (_, n) => n - 1); }
        });
        var options = new MutationRecoveryWorkerOptions
        {
            PollInterval = TimeSpan.FromMilliseconds(40), MaxRecordBackoff = TimeSpan.FromMilliseconds(160),
            MaxFailureBackoff = TimeSpan.FromMilliseconds(160), BatchSize = 20, MaxConcurrency = 3, JitterFraction = 0,
        };
        using var stop = new CancellationTokenSource();
        var runs = Enumerable.Range(0, 4)
            .Select(_ => Task.Run(() => new MutationRecoveryWorker(Recovery(ledger, flaky), options).RunAsync(stop.Token)))
            .ToArray();

        var all = await Eventually(async () =>
        {
            foreach (var key in keys)
                if ((await ledger.FindAsync("t", "s", key))!.State != MutationExecutionState.Aborted) return false;
            return true;
        }, TimeSpan.FromSeconds(60));
        stop.Cancel();
        await Task.WhenAll(runs);

        Assert.Equal(0, overlap);
        Assert.True(all, "every record settles despite provider timeouts and unknown answers");
        // A provider answer may be discarded when ownership cannot be proven; that is not a settlement. What must hold
        // is that the fenced ledger accepted exactly one settling update per record.
        foreach (var key in keys) Assert.Equal(1, ledger.Settled[key]);
    }

    [Fact]
    public async Task Cancelling_a_worker_mid_reconciliation_stops_the_provider_call_and_frees_the_lease()
    {
        var ledger = new FencedLedger();
        var rec = Abandoned(NewKey());
        await ledger.TryCreateAsync(rec);
        var inCall = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var canceled = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var options = new MutationRecoveryWorkerOptions { PollInterval = TimeSpan.FromMilliseconds(20), JitterFraction = 0 };
        var worker = new MutationRecoveryWorker(Recovery(ledger, new Reconciler(async (q, ct) =>
        {
            if (q.IdempotencyKey != rec.IdempotencyKey) return MutationReconciliationVerdict.Unknown("not ours");
            inCall.TrySetResult();
            try { await Task.Delay(30_000, ct); }
            catch (OperationCanceledException) { canceled.TrySetResult(); throw; }
            return MutationReconciliationVerdict.Applied("late evidence");
        })), options);

        using var stop = new CancellationTokenSource();
        var run = Task.Run(() => worker.RunAsync(stop.Token));
#pragma warning disable xUnit1031
        Assert.True(inCall.Task.Wait(TimeSpan.FromSeconds(10)), "the worker should pick the record up");
#pragma warning restore xUnit1031
        stop.Cancel();

        Assert.True(await Task.WhenAny(run, Task.Delay(TimeSpan.FromSeconds(5))) == run, "the worker loop must stop promptly");
#pragma warning disable xUnit1031
        Assert.True(canceled.Task.Wait(TimeSpan.FromSeconds(3)), "shutdown must stop the provider call");
#pragma warning restore xUnit1031
        Assert.False(worker.Status.Running);
        Assert.NotEqual(MutationExecutionState.Committed, (await ledger.FindByRequestIdAsync(rec.RequestId))!.State);
        Assert.True(ledger.LeaseExpired(rec.RequestId), "the lease is released on shutdown, not left to time out");
        Assert.True(await ledger.TryAcquireRecoveryLeaseAsync(rec.RequestId, "next-replica", TimeSpan.FromSeconds(5)) is not null);
    }

    [Fact]
    public async Task The_background_loop_survives_a_ledger_outage_and_resumes()
    {
        var ledger = new FencedLedger();
        var rec = Abandoned(NewKey());
        await ledger.TryCreateAsync(rec);
        var options = new MutationRecoveryWorkerOptions
        {
            PollInterval = TimeSpan.FromMilliseconds(30), MaxFailureBackoff = TimeSpan.FromMilliseconds(200), JitterFraction = 0,
        };
        var worker = new MutationRecoveryWorker(Recovery(ledger, new Reconciler((q, _) => Task.FromResult(
            q.IdempotencyKey == rec.IdempotencyKey ? MutationReconciliationVerdict.NotApplied("tombstoned") : MutationReconciliationVerdict.Unknown("not ours")))), options);
        ledger.Down = true;
        using var stop = new CancellationTokenSource();
        var run = Task.Run(() => worker.RunAsync(stop.Token));

        Assert.True(await Eventually(() => Task.FromResult(worker.Status.FailedPasses >= 2), TimeSpan.FromSeconds(10)), "passes fail while the ledger is down");
        Assert.True(worker.Status.Running, "the loop keeps running through the outage");
        ledger.Down = false;
        Assert.True(await Eventually(async () => (await ledger.FindAsync("t", "s", rec.IdempotencyKey))!.State == MutationExecutionState.Aborted,
            TimeSpan.FromSeconds(30)), "recovery resumes once the ledger is back");

        stop.Cancel();
        await run;
    }
}
