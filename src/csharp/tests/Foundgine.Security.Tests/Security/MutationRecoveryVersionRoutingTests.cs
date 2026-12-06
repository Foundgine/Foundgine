using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic;
using Foundgine.Runtime.ControlPlane.AuditLog;
using Foundgine.Runtime.Recovery;
using Foundgine.Runtime.Semantics;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>A record is reconciled only by the engine of the model version that wrote it.</summary>
public sealed class MutationRecoveryVersionRoutingTests
{
    private static readonly DateTimeOffset T0 = new(2026, 1, 2, 3, 4, 5, TimeSpan.Zero);

    private sealed class FixedTime(DateTimeOffset now) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => now;
    }

    private sealed class CountingReconciler(MutationReconciliationVerdict verdict) : IMutationReconciler
    {
        public int Calls;
        public ValueTask<MutationReconciliationVerdict> ReconcileAsync(MutationReconciliationQuery query, CancellationToken cancellationToken = default)
        {
            Interlocked.Increment(ref Calls);
            return ValueTask.FromResult(verdict);
        }
    }

    private sealed class ByVersionRouter(IMutationExecutionLedger ledger, Dictionary<string, MutationRecovery> engines) : IMutationRecoveryRouter
    {
        public int Disposed;
        public ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken cancellationToken = default)
            => ledger.ListUnresolvedAsync(limit, cancellationToken);
        public MutationRecoveryRoute? Route(MutationExecutionRecord record)
            => record.SemanticVersion is { } v && engines.TryGetValue(v, out var e)
                ? new MutationRecoveryRoute(e, new Counter(this)) : null;
        private sealed class Counter(ByVersionRouter owner) : IDisposable { public void Dispose() => Interlocked.Increment(ref owner.Disposed); }
    }

    private static MutationExecutionRecord Started(string key, string? version, string? fingerprint)
    {
        var receipt = new ExecutionReceipt("r-" + key, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
            T0, T0, [1], ["write"], "pending", CorrelationId: "corr-" + key);
        return new MutationExecutionRecord("t", "s", key, "r-" + key, "plan", "corr-" + key, MutationExecutionState.Started, 1,
            0, T0, T0, T0.AddSeconds(60), receipt, [], false, null, version, fingerprint);
    }

    private static MutationRecoveryWorkerOptions Opts() => new() { PollInterval = TimeSpan.FromSeconds(10), BatchSize = 10, JitterFraction = 0 };

    [Fact]
    public async Task Each_record_is_reconciled_by_the_engine_of_its_own_version_and_unknown_versions_are_left_alone()
    {
        var time = new FixedTime(T0.AddHours(1));
        var ledger = new InMemoryMutationExecutionLedger();
        await ledger.TryCreateAsync(Started("a", "v1", "fp1"));
        await ledger.TryCreateAsync(Started("b", "v2", "fp2"));
        await ledger.TryCreateAsync(Started("c", "v0-retired", "fp0"));
        var v1 = new CountingReconciler(MutationReconciliationVerdict.NotApplied("gone"));
        var v2 = new CountingReconciler(MutationReconciliationVerdict.NotApplied("gone"));
        var router = new ByVersionRouter(ledger, new()
        {
            ["v1"] = new MutationRecovery(ledger, v1, new InMemoryAuditLog(), time),
            ["v2"] = new MutationRecovery(ledger, v2, new InMemoryAuditLog(), time),
        });
        var worker = new MutationRecoveryWorker(router, Opts(), time, () => 0.5);

        var pass = await worker.RunOnceAsync();

        Assert.Equal(3, pass.Listed);
        Assert.Equal(2, pass.Aborted);
        Assert.Equal(1, pass.Unroutable);
        Assert.Equal(1, v1.Calls);
        Assert.Equal(1, v2.Calls);
        Assert.Equal(2, router.Disposed); // routes are released after reconciling
        Assert.Equal(1, worker.Status.Unroutable);
        Assert.Equal(MutationExecutionState.Started, (await ledger.FindAsync("t", "s", "c", "v0-retired", "fp0"))!.State);
        // the unroutable record is deferred, not retried on the next pass
        Assert.Equal(0, (await worker.RunOnceAsync()).Attempted);
    }

    [Fact]
    public async Task The_versioned_router_never_routes_unknown_versions_changed_fingerprints_or_unversioned_records()
    {
        var model = new SemanticModelBuilder().Build();
        var models = new FoundgineModelCatalog([("v1", model)], "v1");
        var router = new FoundgineVersionedMutationRecoveryRouter(new ThrowingCatalog(), models);
        var good = models.Get("v1").Model.ContractFingerprint;

        Assert.Null(router.Route(Started("a", null, null)));                 // unversioned record
        Assert.Null(router.Route(Started("b", "v9", good)));                 // version not registered
        Assert.Null(router.Route(Started("c", "v1", "not-the-fingerprint"))); // contract changed since it was written
        await Task.CompletedTask;
    }

    // Any use of the catalog fails the test: the router must reject these records before touching an engine.
    private sealed class ThrowingCatalog : IFoundgineVersionedMutationCatalog
    {
        public Foundgine.Runtime.IFoundgineMutations Get(string label) => throw new Xunit.Sdk.XunitException("catalog consulted");
        public Foundgine.Runtime.IFoundgineMutations GetDefault() => throw new Xunit.Sdk.XunitException("catalog consulted");
        public FoundgineVersionedMutationLease Acquire(string label) => throw new Xunit.Sdk.XunitException("catalog consulted");
        public FoundgineVersionedMutationLease AcquireDefault() => throw new Xunit.Sdk.XunitException("catalog consulted");
    }
}
