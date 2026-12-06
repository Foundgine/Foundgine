using Foundgine.Runtime.Semantics;
using Xunit;

namespace Foundgine.Semantics.Tests;

public sealed class FoundgineVersionLifecycleCoordinatorTests
{
    [Fact]
    public void Retirement_ClosesAdmission_ButAllowsExistingLeaseRenewal_AndWaitsForRelease()
    {
        var coordinator = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"]);
        var epoch = coordinator.AcquireLease("v1", "lease-a", TimeSpan.FromMinutes(1));
        var retirementEpoch = coordinator.BeginRetirement("v1");

        Assert.True(retirementEpoch > epoch);
        Assert.True(coordinator.RenewLease("v1", "lease-a", epoch, TimeSpan.FromMinutes(1)));
        Assert.Throws<InvalidOperationException>(() => coordinator.AcquireLease("v1", "lease-b", TimeSpan.FromMinutes(1)));
        Assert.Throws<InvalidOperationException>(() => coordinator.CompleteRetirement("v1", retirementEpoch));

        coordinator.ReleaseLease("v1", "lease-a", epoch);
        coordinator.CompleteRetirement("v1", retirementEpoch);
        Assert.Equal(FoundgineModelLifecycleState.Retired, coordinator.GetSnapshot("v1").State);
    }

    [Fact]
    public void ExpiredLease_IsReaped_AndCannotBeRenewed()
    {
        var clock = new ManualTimeProvider();
        var coordinator = new InMemoryFoundgineVersionLifecycleCoordinator(["v1"], clock);
        var epoch = coordinator.AcquireLease("v1", "lease-a", TimeSpan.FromSeconds(5));
        clock.Advance(TimeSpan.FromSeconds(6));
        Assert.False(coordinator.RenewLease("v1", "lease-a", epoch, TimeSpan.FromSeconds(5)));
        Assert.Equal(0, coordinator.GetSnapshot("v1").ActiveLeaseCount);
    }

    private sealed class ManualTimeProvider : TimeProvider
    {
        private DateTimeOffset _now = DateTimeOffset.Parse("2026-01-01T00:00:00Z");
        public override DateTimeOffset GetUtcNow() => _now;
        public void Advance(TimeSpan amount) => _now += amount;
    }
}
