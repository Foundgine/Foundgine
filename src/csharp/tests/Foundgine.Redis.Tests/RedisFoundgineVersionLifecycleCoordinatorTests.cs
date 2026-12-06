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

    [Fact]
    public void Fails_closed_when_initialized_state_is_missing()
    {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator(new ErrBackend(), ["v1"]);
        Assert.Throws<InvalidOperationException>(() => coordinator.GetSnapshot("v1"));
        Assert.Throws<InvalidOperationException>(() => coordinator.BeginRetirement("v1"));
        Assert.Throws<InvalidOperationException>(() => coordinator.AcquireLease("v1", "l", TimeSpan.FromSeconds(1)));
    }

    [Fact]
    public void Accepts_legacy_mixed_case_state_replies()
    {
        var coordinator = new RedisFoundgineVersionLifecycleCoordinator(new FixedBackend(["Retired", "3", "0"]), ["v1"]);
        Assert.Equal(FoundgineModelLifecycleState.Retired, coordinator.GetSnapshot("v1").State);
    }

    [Fact]
    public void Passes_initialized_marker_as_fourth_key_in_the_same_slot()
    {
        var backend = new CaptureBackend();
        _ = new RedisFoundgineVersionLifecycleCoordinator(backend, ["v1"]).GetSnapshot("v1");
        Assert.Equal(4, backend.AllKeys[0].Count);
        var tag = backend.AllKeys[0][0][backend.AllKeys[0][0].IndexOf('{')..(backend.AllKeys[0][0].IndexOf('}') + 1)];
        Assert.All(backend.AllKeys[0], k => Assert.Contains(tag, k));
    }

    private sealed class DownBackend : IRedisScriptBackend
    { public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) => throw new IOException("offline"); }
    private sealed class CaptureBackend : IRedisScriptBackend
    {
        public List<string> Keys { get; } = [];
        public List<IReadOnlyList<string>> AllKeys { get; } = [];
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
        { Keys.Add(keys[0]); AllKeys.Add(keys); return ["ACTIVE", "1", "0"]; }
    }
    private sealed class ErrBackend : IRedisScriptBackend
    { public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) => ["ERR", "Lifecycle state is missing for an initialized version; failing closed."]; }
    private sealed class FixedBackend(string[] reply) : IRedisScriptBackend
    { public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) => reply; }
}
