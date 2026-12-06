using System.Diagnostics;
using Foundgine.Core.Semantic;
using Foundgine.Runtime.Semantics;
using Xunit;
using static Xunit.Assert;

namespace Foundgine.Semantics.Tests;

/// <summary>Catalog behaviour against a lifecycle coordinator: no remote call under the catalog lock, best-effort
/// release, and consistent retirement across replicas that share one coordinator.</summary>
public sealed class FoundgineVersionedRuntimeCatalogCoordinationTests
{
    public class CountingProxy : System.Reflection.DispatchProxy, IDisposable
    {
        public static int DisposeCount;
        public void Dispose() => Interlocked.Increment(ref DisposeCount);
        protected override object? Invoke(System.Reflection.MethodInfo? targetMethod, object?[]? args)
            => throw new NotSupportedException("Lifecycle-only test proxy.");
    }

    private static FoundgineModelCatalog Models(params string[] labels)
    {
        var model = new SemanticModelBuilder().Build();
        return new FoundgineModelCatalog(labels.Select(l => (l, model)), labels[0]);
    }

    private static Foundgine.Runtime.IFoundgine NewEngine(FoundgineModelRegistration _) =>
        System.Reflection.DispatchProxy.Create<Foundgine.Runtime.IFoundgine, CountingProxy>();

    /// <summary>Delegates to a real coordinator but lets a test block or fail individual operations.</summary>
    private sealed class ControlledCoordinator(IFoundgineVersionLifecycleCoordinator inner) : IFoundgineVersionLifecycleCoordinator
    {
        public ManualResetEventSlim? AcquireGate;
        public ManualResetEventSlim AcquireEntered { get; } = new(false);
        public bool FailAcquire;
        public bool FailRelease;
        public FoundgineVersionLifecycleSnapshot GetSnapshot(string version) => inner.GetSnapshot(version);
        public long AcquireLease(string version, string leaseId, TimeSpan leaseDuration)
        {
            AcquireEntered.Set();
            AcquireGate?.Wait(TimeSpan.FromSeconds(30));
            if (FailAcquire) throw new InvalidOperationException("coordinator unavailable");
            return inner.AcquireLease(version, leaseId, leaseDuration);
        }
        public bool RenewLease(string version, string leaseId, long fencingEpoch, TimeSpan leaseDuration) =>
            inner.RenewLease(version, leaseId, fencingEpoch, leaseDuration);
        public void ReleaseLease(string version, string leaseId, long fencingEpoch)
        {
            if (FailRelease) throw new InvalidOperationException("coordinator unavailable");
            inner.ReleaseLease(version, leaseId, fencingEpoch);
        }
        public long BeginRetirement(string version) => inner.BeginRetirement(version);
        public void CompleteRetirement(string version, long fencingEpoch) => inner.CompleteRetirement(version, fencingEpoch);
    }

    [Fact]
    public void A_slow_coordinator_call_does_not_block_other_resolutions()
    {
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(["v1", "v2"]))
        { AcquireGate = new ManualResetEventSlim(false) };
        var runtimes = new FoundgineVersionedRuntimeCatalog(Models("v1", "v2"), NewEngine, coordinator);

        var slow = Task.Run(() => runtimes.Acquire("v1"));
        True(coordinator.AcquireEntered.Wait(TimeSpan.FromSeconds(10)));

        // v1's lease acquisition is stuck inside the coordinator. Other work must still complete.
        var other = Task.Run(() => runtimes.Get("v2"));
#pragma warning disable xUnit1031
        True(other.Wait(TimeSpan.FromSeconds(10)), "Get(v2) was blocked behind a coordinator call made under the lock.");
#pragma warning restore xUnit1031
        var state = Task.Run(() => runtimes.GetLifecycleState("v1"));
#pragma warning disable xUnit1031
        True(state.Wait(TimeSpan.FromSeconds(10)));
#pragma warning restore xUnit1031

        coordinator.AcquireGate!.Set();
#pragma warning disable xUnit1031
        Debug.Assert(slow.Result != null, "slow.Result != null");
        slow.Result.Dispose();
#pragma warning restore xUnit1031
    }

    [Fact]
    public void A_pending_lease_acquisition_keeps_retirement_from_disposing_the_engine()
    {
        CountingProxy.DisposeCount = 0;
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]))
        { AcquireGate = new ManualResetEventSlim(false) };
        var runtimes = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, coordinator);

        var pending = Task.Run(() => runtimes.Acquire("v1"));
        True(coordinator.AcquireEntered.Wait(TimeSpan.FromSeconds(10)));
        runtimes.BeginRetirement("v1");
        Throws<InvalidOperationException>(() => runtimes.CompleteRetirement("v1"));
        Equal(0, CountingProxy.DisposeCount);

        coordinator.AcquireGate!.Set();
        // The coordinator closed admission before the lease was granted, so the acquisition fails and frees its slot.
        ThrowsAny<InvalidOperationException>(() => pending.GetAwaiter().GetResult());
        runtimes.CompleteRetirement("v1");
        Equal(1, CountingProxy.DisposeCount);
    }

    [Fact]
    public void A_failed_lease_acquisition_does_not_leak_a_local_slot()
    {
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(["v1"])) { FailAcquire = true };
        var runtimes = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, coordinator);

        Throws<InvalidOperationException>(() => runtimes.Acquire("v1"));
        runtimes.BeginRetirement("v1");
        runtimes.CompleteRetirement("v1");
        Equal(FoundgineModelLifecycleState.Retired, runtimes.GetLifecycleState("v1"));
    }

    [Fact]
    public void Disposing_a_lease_survives_a_failed_release_and_reports_it()
    {
        var coordinator = new ControlledCoordinator(new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]));
        var reported = new List<(string Label, Exception Failure)>();
        var runtimes = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, coordinator,
            onLeaseReleaseFailure: (label, failure) => reported.Add((label, failure)));

        var lease = runtimes.Acquire("v1");
        coordinator.FailRelease = true;
        lease.Dispose(); // must not throw

        Single(reported);
        Equal("v1", reported[0].Label);
        // The lease is still held by the coordinator until it expires, so retirement correctly waits.
        runtimes.BeginRetirement("v1");
        Throws<InvalidOperationException>(() => runtimes.CompleteRetirement("v1"));
        // The local slot was freed regardless, so a second Dispose is a harmless no-op.
        lease.Dispose();
    }

    [Fact]
    public void A_replica_that_did_not_start_retirement_can_complete_it()
    {
        CountingProxy.DisposeCount = 0;
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        var a = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared);
        var b = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared);
        using (a.Acquire("v1")) { }
        using (b.Acquire("v1")) { }

        a.BeginRetirement("v1");
        // B never called BeginRetirement: it must not throw "must enter retirement" or KeyNotFoundException.
        Throws<InvalidOperationException>(() => b.Get("v1"));
        b.CompleteRetirement("v1");
        Equal(FoundgineModelLifecycleState.Retired, b.GetLifecycleState("v1"));
        Equal(1, CountingProxy.DisposeCount);

        // A converges: the cluster is already retired, A releases its own engine and does not fail.
        a.CompleteRetirement("v1");
        Equal(2, CountingProxy.DisposeCount);
        Equal(FoundgineModelLifecycleState.Retired, a.GetLifecycleState("v1"));
    }

    [Fact]
    public void Beginning_retirement_of_a_version_the_cluster_already_retired_is_rejected_on_every_replica()
    {
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        var a = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared);
        var b = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared);

        a.BeginRetirement("v1");
        a.CompleteRetirement("v1");

        Throws<InvalidOperationException>(() => b.BeginRetirement("v1"));
        // The failed call must not drag B's local state to Retiring with a stale epoch; it stays observable as Retired.
        Equal(FoundgineModelLifecycleState.Retired, b.GetLifecycleState("v1"));
    }

    [Fact]
    public void A_replica_with_an_in_flight_execution_does_not_dispose_when_the_cluster_retires()
    {
        CountingProxy.DisposeCount = 0;
        var shared = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        var a = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared);
        var b = new FoundgineVersionedRuntimeCatalog(Models("v1"), NewEngine, shared);

        var held = b.Acquire("v1");
        a.BeginRetirement("v1");
        Throws<InvalidOperationException>(() => a.CompleteRetirement("v1")); // B's lease is still live
        held.Dispose();
        a.CompleteRetirement("v1");
        Equal(FoundgineModelLifecycleState.Retired, a.GetLifecycleState("v1"));
    }
}
