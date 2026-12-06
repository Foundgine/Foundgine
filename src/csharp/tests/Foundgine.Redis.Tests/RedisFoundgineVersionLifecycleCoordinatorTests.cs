using Foundgine.Providers.Redis;
using Foundgine.Runtime.Semantics;
using Xunit;
using Xunit.Sdk;

namespace Foundgine.Redis.Tests;

public sealed class RedisFoundgineVersionLifecycleCoordinatorTests
{
    [Fact]
    public void Rejects_unknown_versions_before_redis_access()
    {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator(new DownBackend(), ["v1"]);
        Assert.Throws<KeyNotFoundException>(() => coordinator.GetSnapshot("v2"));
    }

    [Fact]
    public void Fails_closed_when_redis_is_unavailable()
    {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator(new DownBackend(), ["v1"]);
        Assert.Throws<InvalidOperationException>(() => coordinator.GetSnapshot("v1"));
    }

    [Fact]
    public void Uses_distinct_cluster_hash_slots_per_version()
    {
        var backend = new CaptureBackend();
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator(backend, ["v1", "v2"]);
        _ = coordinator.GetSnapshot("v1");
        var first = backend.Keys[0];
        _ = coordinator.GetSnapshot("v2");
        Assert.NotEqual(first, backend.Keys[1]);
        Assert.Contains("{", first);
    }

    [RedisFact]
    public void Redis_coordinates_admission_renewal_and_cluster_retirement()
    {
        var redis = RespRedis.FromEnvironment() ?? throw SkipException.ForSkip("Set FOUNDGINE_REDIS to run live Redis integration tests.");
        var prefix = $"foundgine:test:{Guid.NewGuid():N}";
        var a = new RedisFoundgineVersionLifecycleCoordinator(redis, ["v1", "v2"], prefix);
        var b = new RedisFoundgineVersionLifecycleCoordinator(redis, ["v1", "v2"], prefix);
        var epoch = a.AcquireLease("v1", "replica-a-request-1", TimeSpan.FromSeconds(30));
        Assert.Equal(1, b.GetSnapshot("v1").ActiveLeaseCount);
        var retiringEpoch = b.BeginRetirement("v1");
        Assert.True(retiringEpoch > epoch);
        Assert.Throws<InvalidOperationException>(() => a.AcquireLease("v1", "new-request", TimeSpan.FromSeconds(30)));
        Assert.True(a.RenewLease("v1", "replica-a-request-1", epoch, TimeSpan.FromSeconds(30)));
        Assert.Throws<InvalidOperationException>(() => b.CompleteRetirement("v1", retiringEpoch));
        a.ReleaseLease("v1", "replica-a-request-1", epoch);
        b.CompleteRetirement("v1", retiringEpoch);
        Assert.Equal(FoundgineModelLifecycleState.Retired, a.GetSnapshot("v1").State);
        Assert.Equal(FoundgineModelLifecycleState.Active, a.GetSnapshot("v2").State);
    }

    private sealed class DownBackend : IRedisScriptBackend
    { public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) => throw new IOException("offline"); }
    private sealed class CaptureBackend : IRedisScriptBackend
    {
        public List<string> Keys { get; } = [];
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
        { Keys.Add(keys[0]); return ["Active", "1", "0"]; }
    }
}
