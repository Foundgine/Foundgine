using Foundgine.Core.Semantic;
using Foundgine.Runtime.Semantics;
using Xunit;

namespace Foundgine.Semantics.Tests;

/// <summary>Automatic renewal, local validity window and loss signalling of a distributed version lease.</summary>
public sealed class FoundgineVersionedRuntimeLeaseHeartbeatTests
{
    public class IdleProxy : System.Reflection.DispatchProxy
    {
        protected override object? Invoke(System.Reflection.MethodInfo? targetMethod, object?[]? args)
            => throw new NotSupportedException("Lifecycle-only test proxy.");
    }

    private static FoundgineModelCatalog Models(params string[] labels)
    {
        var model = new SemanticModelBuilder().Build();
        return new FoundgineModelCatalog(labels.Select(l => (l, model)), labels[0]);
    }

    private static Foundgine.Runtime.IFoundgine NewEngine(FoundgineModelRegistration _) =>
        System.Reflection.DispatchProxy.Create<Foundgine.Runtime.IFoundgine, IdleProxy>();

    /// <summary>Delegates to a real coordinator but lets a test refuse, fail or hang renewals.</summary>
    private sealed class ScriptedCoordinator(IFoundgineVersionLifecycleCoordinator inner) : IFoundgineVersionLifecycleCoordinator
    {
        public int Renewals;
        public volatile bool Refuse;
        public volatile bool Fail;
        public ManualResetEventSlim? HangGate;
        public FoundgineVersionLifecycleSnapshot GetSnapshot(string version) => inner.GetSnapshot(version);
        public long AcquireLease(string version, string leaseId, TimeSpan leaseDuration) => inner.AcquireLease(version, leaseId, leaseDuration);
        public bool RenewLease(string version, string leaseId, long fencingEpoch, TimeSpan leaseDuration)
        {
            Interlocked.Increment(ref Renewals);
            HangGate?.Wait(TimeSpan.FromSeconds(5));
            if (Fail) throw new InvalidOperationException("coordinator unavailable");
            if (Refuse) return false;
            return inner.RenewLease(version, leaseId, fencingEpoch, leaseDuration);
        }
        public void ReleaseLease(string version, string leaseId, long fencingEpoch) => inner.ReleaseLease(version, leaseId, fencingEpoch);
        public long BeginRetirement(string version) => inner.BeginRetirement(version);
        public void CompleteRetirement(string version, long fencingEpoch) => inner.CompleteRetirement(version, fencingEpoch);
    }

    private static (FoundgineVersionedRuntimeCatalog Catalog, ScriptedCoordinator Coordinator, InMemoryFoundgineVersionLifecycleCoordinator Shared) Create(TimeSpan lease, TimeSpan? heartbeat = null)
    {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        var scripted = new ScriptedCoordinator(shared);
        return (new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, scripted, lease, null, heartbeat), scripted, shared);
    }

    [Fact]
    public async Task Heartbeat_keeps_a_lease_alive_beyond_its_distributed_duration()
    {
        var (catalog, coordinator, shared) = Create(TimeSpan.FromMilliseconds(300));
        using (var lease = catalog.Acquire("v1"))
        {
            await Task.Delay(900);
            Assert.True(lease.IsHeld);
            Assert.True(coordinator.Renewals >= 2);
            Assert.Equal(1, shared.GetSnapshot("v1").ActiveLeaseCount);
        }
        Assert.Equal(0, shared.GetSnapshot("v1").ActiveLeaseCount);
    }

    [Fact]
    public async Task Disabled_heartbeat_lets_the_lease_expire_unless_renewed_manually()
    {
        var (catalog, coordinator, shared) = Create(TimeSpan.FromMilliseconds(150), TimeSpan.Zero);
        using var lease = catalog.Acquire("v1");
        await Task.Delay(400);
        Assert.Equal(0, coordinator.Renewals);
        Assert.Equal(0, shared.GetSnapshot("v1").ActiveLeaseCount);
        Assert.False(lease.Renew());
    }

    [Fact]
    public async Task Refused_renewal_loses_the_lease_and_cancels_the_token()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromMilliseconds(400), TimeSpan.FromMilliseconds(40));
        using var lease = catalog.Acquire("v1");
        coordinator.Refuse = true;
        await Task.Delay(300);
        Assert.True(lease.LostToken.IsCancellationRequested);
        Assert.False(lease.IsHeld);
        Assert.False(lease.Renew());
        Assert.Throws<InvalidOperationException>(lease.ThrowIfLost);
    }

    [Fact]
    public async Task Transient_failure_is_tolerated_inside_the_window_but_a_long_outage_loses_the_lease()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromMilliseconds(500), TimeSpan.FromMilliseconds(60));
        using var lease = catalog.Acquire("v1");
        await Task.Delay(100);
        coordinator.Fail = true;
        await Task.Delay(150);
        Assert.True(lease.IsHeld);
        await Task.Delay(700);
        Assert.False(lease.IsHeld);
        Assert.True(lease.LostToken.IsCancellationRequested);
    }

    [Fact]
    public async Task Hung_renewal_is_covered_by_the_watchdog()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromMilliseconds(250), TimeSpan.FromMilliseconds(50));
        using var lease = catalog.Acquire("v1");
        coordinator.HangGate = new ManualResetEventSlim(false);
        // Loss must be signalled in bounded time; poll instead of assuming exact timing on a loaded CI runner.
        Assert.True(lease.LostToken.WaitHandle.WaitOne(TimeSpan.FromSeconds(4)));
        Assert.True(lease.LostToken.IsCancellationRequested);
        Assert.False(lease.IsHeld);
        coordinator.HangGate.Set();
    }

    [Fact]
    public void Explicit_renew_still_propagates_coordinator_failures()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromSeconds(5), TimeSpan.FromSeconds(2));
        using var lease = catalog.Acquire("v1");
        coordinator.Fail = true;
        Assert.Throws<InvalidOperationException>(() => lease.Renew());
    }

    [Fact]
    public async Task Dispose_stops_renewals_and_is_idempotent()
    {
        var (catalog, coordinator, shared) = Create(TimeSpan.FromMilliseconds(300), TimeSpan.FromMilliseconds(40));
        var lease = catalog.Acquire("v1");
        await Task.Delay(150);
        lease.Dispose(); lease.Dispose();
        var after = coordinator.Renewals;
        await Task.Delay(200);
        Assert.True(coordinator.Renewals <= after + 1);
        Assert.False(lease.IsHeld);
        Assert.Equal(0, shared.GetSnapshot("v1").ActiveLeaseCount);
    }

    [Fact]
    public void Rejects_a_heartbeat_interval_that_is_not_shorter_than_the_lease_duration()
    {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        Assert.Throws<ArgumentOutOfRangeException>(() => new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared, TimeSpan.FromMinutes(2), null, TimeSpan.FromMinutes(2)));
        Assert.Throws<ArgumentOutOfRangeException>(() => new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared, TimeSpan.FromMinutes(2), null, TimeSpan.FromSeconds(-1)));
    }
}
