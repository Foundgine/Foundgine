using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Runtime.ControlPlane.AuditLog;
using Foundgine.Runtime.Recovery;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>Scheduling, deferral, failure isolation and lifecycle of the provider-independent recovery worker (parity with the Java tests).</summary>
public sealed class MutationRecoveryWorkerTests
{
    private static readonly DateTimeOffset T0 = new(2026, 1, 2, 3, 4, 5, TimeSpan.Zero);

    private sealed class MovableTime(DateTimeOffset start) : TimeProvider
    {
        private long _ticks = start.UtcTicks;
        public override DateTimeOffset GetUtcNow() => new(Interlocked.Read(ref _ticks), TimeSpan.Zero);
        public void Advance(TimeSpan d) => Interlocked.Add(ref _ticks, d.Ticks);
    }

    private sealed class Reconciler(Func<MutationReconciliationQuery, Task<MutationReconciliationVerdict>> answer) : IMutationReconciler
    {
        public async ValueTask<MutationReconciliationVerdict> ReconcileAsync(MutationReconciliationQuery query, CancellationToken cancellationToken = default)
            => await answer(query);
    }

    private sealed class ListingLedger(Func<int, Task<IReadOnlyList<MutationExecutionRecord>>> list) : IMutationExecutionLedger
    {
        public readonly InMemoryMutationExecutionLedger Inner = new();
        public ValueTask<MutationLedgerCreateResult> TryCreateAsync(MutationExecutionRecord record, CancellationToken ct = default) => Inner.TryCreateAsync(record, ct);
        public ValueTask<MutationExecutionRecord?> TryUpdateAsync(long expectedVersion, MutationExecutionRecord updated, CancellationToken ct = default) => Inner.TryUpdateAsync(expectedVersion, updated, ct);
        public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string key, CancellationToken ct = default) => Inner.FindAsync(tenant, subject, key, ct);
        public ValueTask<MutationExecutionRecord?> FindAsync(string? tenant, string? subject, string key, string? semanticVersion, string? contractFingerprint, CancellationToken ct = default)
            => Inner.FindAsync(tenant, subject, key, semanticVersion, contractFingerprint, ct);
        public ValueTask<MutationExecutionRecord?> FindByRequestIdAsync(string requestId, CancellationToken ct = default) => Inner.FindByRequestIdAsync(requestId, ct);
        public async ValueTask<IReadOnlyList<MutationExecutionRecord>> ListUnresolvedAsync(int limit, CancellationToken ct = default) => await list(limit);
    }

    private static MutationExecutionRecord Started(string key)
    {
        var receipt = new ExecutionReceipt("r-" + key, "pending", "sm-1", 1, 1, 1, 1, "intent", "plan", "auth", "provider",
            T0, T0, [1], ["write"], "pending", CorrelationId: "corr-" + key);
        return new MutationExecutionRecord("t", "s", key, "r-" + key, "plan", "corr-" + key, MutationExecutionState.Started, 1,
            0, T0, T0, T0.AddSeconds(60), receipt, [], false, null);
    }

    private static async Task<InMemoryMutationExecutionLedger> Seeded(params string[] keys)
    {
        var ledger = new InMemoryMutationExecutionLedger();
        foreach (var k in keys) await ledger.TryCreateAsync(Started(k));
        return ledger;
    }

    private static MutationRecoveryWorkerOptions Opts() => new()
    {
        PollInterval = TimeSpan.FromSeconds(10), BatchSize = 10, JitterFraction = 0,
    };

    private static MutationRecoveryWorker Worker(IMutationExecutionLedger ledger, IMutationReconciler r,
        MutationRecoveryWorkerOptions o, TimeProvider time)
        => new(new MutationRecovery(ledger, r, new InMemoryAuditLog(), time), o, time, () => 0.5);

    private static readonly Reconciler NotApplied = new(_ => Task.FromResult(MutationReconciliationVerdict.NotApplied("gone")));

    [Fact]
    public async Task APassSettlesEveryUnresolvedExecution()
    {
        var ledger = await Seeded("a", "b", "c");
        var w = Worker(ledger, NotApplied, Opts(), new MovableTime(T0.AddHours(1)));
        var pass = await w.RunOnceAsync();
        Assert.Equal(3, pass.Listed);
        Assert.Equal(3, pass.Attempted);
        Assert.Equal(3, pass.Aborted);
        Assert.Equal(0, (await w.RunOnceAsync()).Attempted);
        Assert.Equal(3, w.Status.Aborted);
    }

    [Fact]
    public async Task AnInconclusiveRecordIsDeferredThenRetriedWhenItsBackoffElapses()
    {
        var ledger = await Seeded("a");
        var calls = 0;
        var time = new MovableTime(T0.AddHours(1));
        var w = Worker(ledger, new Reconciler(_ =>
        {
            Interlocked.Increment(ref calls);
            return Task.FromResult(MutationReconciliationVerdict.Unknown("not yet"));
        }), Opts(), time);

        Assert.Equal(1, (await w.RunOnceAsync()).Unresolved);
        Assert.Equal(1, calls);
        Assert.Equal(0, (await w.RunOnceAsync()).Attempted); // deferred
        Assert.Equal(1, calls);

        time.Advance(TimeSpan.FromSeconds(11)); // first backoff = PollInterval
        Assert.Equal(1, (await w.RunOnceAsync()).Attempted);
        Assert.Equal(2, calls);

        time.Advance(TimeSpan.FromSeconds(11)); // second backoff doubled to 20 s: still deferred
        Assert.Equal(0, (await w.RunOnceAsync()).Attempted);
        time.Advance(TimeSpan.FromSeconds(10));
        Assert.Equal(1, (await w.RunOnceAsync()).Attempted);
        Assert.Equal(3, calls);
    }

    [Fact]
    public async Task ADeferredRecordCannotStarveNewerOnes()
    {
        var ledger = await Seeded("old1", "old2", "new");
        var w = Worker(ledger, new Reconciler(q => Task.FromResult(q.IdempotencyKey.StartsWith("old", StringComparison.Ordinal)
                ? MutationReconciliationVerdict.Unknown("stuck")
                : MutationReconciliationVerdict.NotApplied("gone"))),
            Opts() with { BatchSize = 2 }, new MovableTime(T0.AddHours(1)));
        Assert.Equal(2, (await w.RunOnceAsync()).Attempted); // old1, old2 stay in doubt and are deferred
        var second = await w.RunOnceAsync();
        Assert.Equal(1, second.Attempted); // the scan widens past the deferred records
        Assert.Equal(1, second.Aborted);
    }

    [Fact]
    public async Task AFailingRecordDoesNotStopTheRestOfThePass()
    {
        var ledger = await Seeded("bad", "good");
        var w = Worker(ledger, new Reconciler(q => q.IdempotencyKey == "bad"
                ? throw new InvalidOperationException("provider down")
                : Task.FromResult(MutationReconciliationVerdict.NotApplied("gone"))),
            Opts(), new MovableTime(T0.AddHours(1)));
        var pass = await w.RunOnceAsync();
        Assert.Equal(2, pass.Attempted);
        Assert.Equal(1, pass.Aborted + pass.Committed);
        Assert.Equal(1, pass.Unresolved + pass.Failed);
        Assert.Equal(MutationExecutionState.Aborted, (await ledger.FindAsync("t", "s", "good"))!.State);
    }

    [Fact]
    public async Task ConcurrencyIsBounded()
    {
        var ledger = await Seeded(Enumerable.Range(0, 8).Select(i => "k" + i).ToArray());
        var running = 0;
        var peak = 0;
        var w = Worker(ledger, new Reconciler(async _ =>
        {
            var now = Interlocked.Increment(ref running);
            int seen;
            while (now > (seen = Volatile.Read(ref peak)) && Interlocked.CompareExchange(ref peak, now, seen) != seen) { }
            await Task.Delay(40);
            Interlocked.Decrement(ref running);
            return MutationReconciliationVerdict.NotApplied("gone");
        }), Opts() with { MaxConcurrency = 2 }, new MovableTime(T0.AddHours(1)));
        Assert.Equal(8, (await w.RunOnceAsync()).Aborted);
        Assert.True(peak <= 2, "peak concurrency " + peak);
        Assert.True(peak >= 2, "work did run in parallel, peak " + peak);
    }

    [Fact]
    public async Task AListingFailureSurfacesFromThePass()
    {
        var ledger = new ListingLedger(_ => throw new InvalidOperationException("ledger unreachable"));
        var w = Worker(ledger, NotApplied, Opts(), new MovableTime(T0.AddHours(1)));
        await Assert.ThrowsAsync<InvalidOperationException>(() => w.RunOnceAsync());
    }

    [Fact]
    public void BackoffDoublesAndIsCapped()
    {
        var b = TimeSpan.FromSeconds(30);
        var max = TimeSpan.FromMinutes(5);
        Assert.Equal(TimeSpan.FromSeconds(30), MutationRecoveryWorker.Backoff(b, 1, max));
        Assert.Equal(TimeSpan.FromSeconds(60), MutationRecoveryWorker.Backoff(b, 2, max));
        Assert.Equal(TimeSpan.FromSeconds(120), MutationRecoveryWorker.Backoff(b, 3, max));
        Assert.Equal(max, MutationRecoveryWorker.Backoff(b, 5, max));
        Assert.Equal(max, MutationRecoveryWorker.Backoff(b, 1_000, max));
    }

    [Fact]
    public async Task TheBackgroundLoopRunsPassesAndStopsWhenCancelled()
    {
        var ledger = await Seeded("a");
        var o = new MutationRecoveryWorkerOptions { PollInterval = TimeSpan.FromMilliseconds(20), JitterFraction = 0 };
        var w = Worker(ledger, NotApplied, o, TimeProvider.System);
        using var cts = new CancellationTokenSource();
        var loop = w.RunAsync(cts.Token);
        await Assert.ThrowsAsync<InvalidOperationException>(() => w.RunAsync(cts.Token));
        var deadline = DateTime.UtcNow.AddSeconds(5);
        while (w.Status.Passes < 2 && DateTime.UtcNow < deadline) await Task.Delay(10);
        Assert.True(w.Status.Passes >= 2);
        Assert.Equal(MutationExecutionState.Aborted, (await ledger.FindAsync("t", "s", "a"))!.State);
        Assert.True(w.Status.Running);
        cts.Cancel();
        await loop.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(w.Status.Running);
    }

    [Fact]
    public async Task ADisabledWorkerReturnsImmediately()
    {
        var w = Worker(await Seeded("a"), NotApplied, Opts() with { Enabled = false }, new MovableTime(T0.AddHours(1)));
        await w.RunAsync(CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
        Assert.False(w.Status.Running);
        Assert.Equal(0, w.Status.Passes);
    }

    [Fact]
    public async Task TheBackgroundLoopSurvivesAFailingLedgerAndRecovers()
    {
        var failing = true;
        var inner = await Seeded();
        var ledger = new ListingLedger(limit => Volatile.Read(ref failing)
            ? throw new InvalidOperationException("ledger unreachable")
            : inner.ListUnresolvedAsync(limit).AsTask());
        var o = new MutationRecoveryWorkerOptions { PollInterval = TimeSpan.FromMilliseconds(10), JitterFraction = 0 };
        var w = Worker(ledger, NotApplied, o, TimeProvider.System);
        using var cts = new CancellationTokenSource();
        var loop = w.RunAsync(cts.Token);
        var deadline = DateTime.UtcNow.AddSeconds(5);
        while (w.Status.FailedPasses < 2 && DateTime.UtcNow < deadline) await Task.Delay(10);
        Assert.True(w.Status.FailedPasses >= 2);
        Assert.Equal(nameof(InvalidOperationException), w.Status.LastFailureType);
        Volatile.Write(ref failing, false);
        while (w.Status.ConsecutiveFailedPasses != 0 && DateTime.UtcNow < deadline) await Task.Delay(10);
        Assert.Equal(0, w.Status.ConsecutiveFailedPasses);
        cts.Cancel();
        await loop.WaitAsync(TimeSpan.FromSeconds(5));
    }

    [Fact]
    public void InvalidOptionsAreRejected()
    {
        var d = MutationRecoveryWorkerOptions.Default;
        Assert.Throws<ArgumentException>(() => (d with { BatchSize = 0 }).Validate());
        Assert.Throws<ArgumentException>(() => (d with { MaxConcurrency = 0 }).Validate());
        Assert.Throws<ArgumentException>(() => (d with { PollInterval = TimeSpan.Zero }).Validate());
        Assert.Throws<ArgumentException>(() => (d with { JitterFraction = 1.5 }).Validate());
        Assert.Throws<ArgumentException>(() => (d with { MaxRecordBackoff = TimeSpan.FromSeconds(1) }).Validate());
        Assert.Throws<ArgumentException>(() => (d with { BatchSize = 2_000 }).Validate());
    }
}
