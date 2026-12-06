using Foundgine.Core.Semantic;
using Foundgine.Runtime.Semantics;
using System.Diagnostics;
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
        public int Failures;
        public volatile bool Refuse;
        public volatile bool Fail;
        public ManualResetEventSlim? HangGate;
        public FoundgineVersionLifecycleSnapshot GetSnapshot(string version) => inner.GetSnapshot(version);
        public long AcquireLease(string version, string leaseId, TimeSpan leaseDuration) => inner.AcquireLease(version, leaseId, leaseDuration);
        public bool RenewLease(string version, string leaseId, long fencingEpoch, TimeSpan leaseDuration)
        {
            Interlocked.Increment(ref Renewals);
            HangGate?.Wait(TimeSpan.FromSeconds(5));
            if (Fail)
            {
                Interlocked.Increment(ref Failures);
                throw new InvalidOperationException("coordinator unavailable");
            }
            if (Refuse) return false;
            return inner.RenewLease(version, leaseId, fencingEpoch, leaseDuration);
        }
        public void ReleaseLease(string version, string leaseId, long fencingEpoch) => inner.ReleaseLease(version, leaseId, fencingEpoch);
        public long BeginRetirement(string version) => inner.BeginRetirement(version);
        public void CompleteRetirement(string version, long fencingEpoch) => inner.CompleteRetirement(version, fencingEpoch);
    }

    /// <summary>Generous upper bound for events that must happen "eventually". It is only ever spent when something is
    /// really broken; a healthy run returns as soon as the condition holds, so a loaded CI runner cannot make a test fail.</summary>
    private static readonly TimeSpan Eventually = TimeSpan.FromSeconds(15);

    /// <summary>Polls instead of sleeping for a fixed time and then asserting a narrow window.</summary>
    private static bool WaitUntil(Func<bool> condition, TimeSpan? timeout = null)
    {
        var limit = Stopwatch.StartNew();
        while (!condition())
        {
            if (limit.Elapsed > (timeout ?? Eventually)) return condition();
            Thread.Sleep(5);
        }
        return true;
    }

    private static (FoundgineVersionedRuntimeCatalog Catalog, ScriptedCoordinator Coordinator, InMemoryFoundgineVersionLifecycleCoordinator Shared) Create(TimeSpan lease, TimeSpan? heartbeat = null)
    {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        var scripted = new ScriptedCoordinator(shared);
        return (new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, scripted, lease, null, heartbeat), scripted, shared);
    }

    [Fact]
    public void Heartbeat_keeps_a_lease_alive_beyond_its_distributed_duration()
    {
        // The lease is only held beyond its distributed duration if renewals really happen, so the proof is "still held
        // after the original duration has elapsed". The window is wide enough that a scheduling hiccup on a busy runner
        // does not starve the heartbeat for a whole lease duration.
        var lease = TimeSpan.FromMilliseconds(800);
        var (catalog, coordinator, shared) = Create(lease, TimeSpan.FromMilliseconds(50));
        var clock = Stopwatch.StartNew();
        using (var held = catalog.Acquire("v1"))
        {
            Assert.True(WaitUntil(() => coordinator.Renewals >= 2 && clock.Elapsed > lease + TimeSpan.FromMilliseconds(200)));
            Assert.True(held.IsHeld);
            Assert.Equal(1, shared.GetSnapshot("v1").ActiveLeaseCount);
        }
        Assert.Equal(0, shared.GetSnapshot("v1").ActiveLeaseCount);
    }

    [Fact]
    public void Disabled_heartbeat_lets_the_lease_expire_unless_renewed_manually()
    {
        var (catalog, coordinator, shared) = Create(TimeSpan.FromMilliseconds(150), TimeSpan.Zero);
        using var lease = catalog.Acquire("v1");
        // Waiting longer than the lease is always safe, so wait for the expiry itself rather than for a fixed time.
        Assert.True(WaitUntil(() => shared.GetSnapshot("v1").ActiveLeaseCount == 0));
        Assert.Equal(0, coordinator.Renewals);
        Assert.False(lease.Renew());
    }

    [Fact]
    public void Refused_renewal_loses_the_lease_and_cancels_the_token()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromSeconds(5), TimeSpan.FromMilliseconds(40));
        using var lease = catalog.Acquire("v1");
        coordinator.Refuse = true;
        // The lease is long, so the only way it is lost here is the refusal itself.
        Assert.True(lease.LostToken.WaitHandle.WaitOne(Eventually));
        Assert.True(lease.LostToken.IsCancellationRequested);
        Assert.False(lease.IsHeld);
        Assert.False(lease.Renew());
        Assert.Throws<InvalidOperationException>(lease.ThrowIfLost);
    }

    [Fact]
    public void Transient_failure_is_tolerated_inside_the_window_but_a_long_outage_loses_the_lease()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromSeconds(2), TimeSpan.FromMilliseconds(50));
        using var lease = catalog.Acquire("v1");
        Assert.True(WaitUntil(() => coordinator.Renewals >= 2));

        coordinator.Fail = true;
        var outage = Stopwatch.StartNew();
        // Wait for the heartbeat to actually hit the outage a few times (events, not elapsed time).
        Assert.True(WaitUntil(() => coordinator.Failures >= 3));

        // Still inside the validity window of the last confirmed renewal. If this runner stalled for most of a
        // lease duration the window may legitimately have passed, so only assert while it provably has not.
        var heldDuringOutage = lease.IsHeld;
        if (outage.Elapsed < TimeSpan.FromMilliseconds(1000))
            Assert.True(heldDuringOutage, "a transient coordinator failure inside the validity window must not lose the lease");

        // A long outage always ends in loss, and loss is final.
        Assert.True(lease.LostToken.WaitHandle.WaitOne(Eventually));
        Assert.False(lease.IsHeld);
        Assert.True(lease.LostToken.IsCancellationRequested);
    }

    [Fact]
    public void Hung_renewal_is_covered_by_the_watchdog()
    {
        var (catalog, coordinator, _) = Create(TimeSpan.FromMilliseconds(250), TimeSpan.FromMilliseconds(50));
        using var lease = catalog.Acquire("v1");
        coordinator.HangGate = new ManualResetEventSlim(false);
        // Loss must be signalled in bounded time; poll instead of assuming exact timing on a loaded CI runner.
        Assert.True(lease.LostToken.WaitHandle.WaitOne(Eventually));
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
    public void Dispose_stops_renewals_and_is_idempotent()
    {
        var (catalog, coordinator, shared) = Create(TimeSpan.FromSeconds(5), TimeSpan.FromMilliseconds(40));
        var lease = catalog.Acquire("v1");
        Assert.True(WaitUntil(() => coordinator.Renewals >= 2));
        lease.Dispose(); lease.Dispose();
        var after = coordinator.Renewals;
        Thread.Sleep(250); // several heartbeat intervals: an overshoot only makes the "no more renewals" check stronger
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
