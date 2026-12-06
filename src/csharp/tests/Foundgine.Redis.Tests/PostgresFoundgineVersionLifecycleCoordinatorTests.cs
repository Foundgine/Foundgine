using Foundgine.Providers.Security.Versioning.Postgres;
using Foundgine.Runtime.Semantics;
using Npgsql;
using Xunit;

namespace Foundgine.Redis.Tests;

public sealed class PostgresFoundgineVersionLifecycleCoordinatorTests
{
    [Fact]
    public void RejectsUnknownVersionBeforeDatabaseAccess()
    {
        using var dataSource = NpgsqlDataSource.Create("Host=127.0.0.1;Port=1;Database=unused;Username=unused;Password=unused;Timeout=1");
        var coordinator = new PostgresFoundgineVersionLifecycleCoordinator(dataSource, ["v1"]);
        Assert.Throws<KeyNotFoundException>(() => coordinator.GetSnapshot("v2"));
    }

    [Fact]
    public void CoordinatesAdmissionRenewalAndRetirementAcrossInstances()
    {
        var connectionString = Environment.GetEnvironmentVariable("FOUNDGINE_POSTGRES_CONNECTION_STRING");
        if (string.IsNullOrWhiteSpace(connectionString)) return;
        using var dataSource = NpgsqlDataSource.Create(connectionString);
        PostgresFoundgineVersionLifecycleMigrator.Apply(dataSource);
        var version = "lifecycle-" + Guid.NewGuid().ToString("N");
        var a = new PostgresFoundgineVersionLifecycleCoordinator(dataSource, [version]);
        var b = new PostgresFoundgineVersionLifecycleCoordinator(dataSource, [version]);
        var leaseEpoch = a.AcquireLease(version, "replica-a", TimeSpan.FromSeconds(20));
        Assert.Equal(1, b.GetSnapshot(version).ActiveLeaseCount);
        var retirementEpoch = b.BeginRetirement(version);
        Assert.True(retirementEpoch > leaseEpoch);
        Assert.Throws<InvalidOperationException>(() => a.AcquireLease(version, "replica-b", TimeSpan.FromSeconds(20)));
        Assert.True(a.RenewLease(version, "replica-a", leaseEpoch, TimeSpan.FromSeconds(20)));
        Assert.Throws<InvalidOperationException>(() => b.CompleteRetirement(version, retirementEpoch));
        a.ReleaseLease(version, "replica-a", leaseEpoch);
        b.CompleteRetirement(version, retirementEpoch);
        Assert.Equal(FoundgineModelLifecycleState.Retired, a.GetSnapshot(version).State);
    }
}
