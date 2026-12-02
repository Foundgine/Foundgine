using Foundgine.Core.Execution;
using Foundgine.Providers.Redis;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.Redis.Tests;

public sealed class RedisResultCacheTests
{
    [Fact]
    public void Independent_instances_share_results_and_global_invalidation()
    {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var generation = first.Generation;
        var result = new ExecutionResult(Array.Empty<ExecutionRow>());

        Assert.True(first.TrySetResult("same-query", result, TimeSpan.FromSeconds(30), generation));
        Assert.True(second.TryGetResult("same-query", out _));

        second.InvalidateAll();
        Assert.False(first.TryGetResult("same-query", out _));
        Assert.False(first.TrySetResult("stale-query", result, TimeSpan.FromSeconds(30), generation));
    }

    [Fact]
    public void Independent_instances_share_handles()
    {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var handle = new ResultHandle(null!, "tenant-a", DateTimeOffset.UtcNow.AddMinutes(1));

        first.SetHandle("opaque-token", handle, TimeSpan.FromMinutes(1));
        Assert.True(second.TryGetHandle("opaque-token", out var actual));
        Assert.Equal("tenant-a", actual.Partition);
    }

    [Fact]
    public async Task Batched_store_and_lookup_span_chunks_and_are_shared_across_instances()
    {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var entries = new List<ResultCacheEntry>();
        var keys = new List<string>();
        for (var i = 0; i < 250; i++)
        {
            entries.Add(new ResultCacheEntry("q" + i, new ExecutionResult(Array.Empty<ExecutionRow>())));
            keys.Add("q" + i);
        }
        keys.Add("absent");

        var stored = await first.StoreAsync(entries, TimeSpan.FromSeconds(30), first.Generation);
        var lookup = await second.LookupAsync(keys);

        Assert.Equal(250, stored);
        Assert.Equal(3, redis.SetManyCalls); // 100 + 100 + 50
        Assert.Equal(3, redis.GetManyCalls); // 100 + 100 + 51
        Assert.Equal(251, lookup.Results.Count);
        for (var i = 0; i < 250; i++) Assert.NotNull(lookup.Results[i]);
        Assert.Null(lookup.Results[250]);
        Assert.Equal(first.Generation, lookup.Generation);
    }

    [Fact]
    public async Task A_batch_stored_under_an_obsolete_generation_is_rejected_and_invalidation_hides_batched_rows()
    {
        var redis = new ScriptRedis();
        var first = new RedisResultCache(redis, new TestCodec());
        var second = new RedisResultCache(redis, new TestCodec());
        var rows = new[]
        {
            new ResultCacheEntry("a", new ExecutionResult(Array.Empty<ExecutionRow>())),
            new ResultCacheEntry("b", new ExecutionResult(Array.Empty<ExecutionRow>()))
        };
        var observed = (await first.LookupAsync(["a", "b"])).Generation;

        Assert.Equal(2, await first.StoreAsync(rows, TimeSpan.FromSeconds(30), observed));
        second.InvalidateAll();

        Assert.Equal(0, await first.StoreAsync(rows, TimeSpan.FromSeconds(30), observed));
        var after = await first.LookupAsync(["a", "b"]);
        Assert.Null(after.Results[0]);
        Assert.Null(after.Results[1]);
        Assert.True(after.Generation > observed);
    }

    [Fact]
    public async Task Empty_batches_need_no_script_call()
    {
        var redis = new ScriptRedis();
        var cache = new RedisResultCache(redis, new TestCodec());
        var row = new ResultCacheEntry("a", new ExecutionResult(Array.Empty<ExecutionRow>()));

        Assert.Equal(0, await cache.StoreAsync([], TimeSpan.FromSeconds(30), 1));
        Assert.Equal(0, await cache.StoreAsync([row], TimeSpan.Zero, 1));
        Assert.Equal(0, redis.SetManyCalls);
        Assert.Empty((await cache.LookupAsync([])).Results);
        Assert.Equal(0, redis.GetManyCalls);
    }

    [Fact]
    public async Task An_async_backend_is_used_for_batches_without_blocking_the_caller()
    {
        var redis = new AsyncScriptRedis();
        var cache = new RedisResultCache(redis, new TestCodec());
        var generation = cache.Generation; // single-key operations stay synchronous
        redis.SyncCalls = 0;

        var pending = cache.LookupAsync(["a", "b"]);
        Assert.False(pending.IsCompleted); // the server has not answered, and no thread is waiting for it
        Assert.Equal(0, redis.SyncCalls);
        Assert.Equal(1, redis.PendingCount);

        redis.CompletePending();
        var lookup = await pending;
        Assert.Equal(generation, lookup.Generation);
        Assert.Null(lookup.Results[0]);
    }

    [Fact]
    public async Task Backend_failures_surface_as_an_unavailable_cache_on_both_paths()
    {
        var failingSync = new RedisResultCache(new FailingRedis(), new TestCodec());
        var syncFailure = await Assert.ThrowsAsync<InvalidOperationException>(async () => await failingSync.LookupAsync(["a"]));
        Assert.Equal("Distributed result cache unavailable.", syncFailure.Message);

        var failingAsync = new RedisResultCache(new FailingAsyncRedis(), new TestCodec());
        var row = new ResultCacheEntry("a", new ExecutionResult(Array.Empty<ExecutionRow>()));
        var asyncFailure = await Assert.ThrowsAsync<InvalidOperationException>(async () =>
            await failingAsync.StoreAsync([row], TimeSpan.FromSeconds(1), 1));
        Assert.Equal("Distributed result cache unavailable.", asyncFailure.Message);
    }

    [Fact]
    public async Task A_malformed_batch_reply_is_an_error_never_a_hit()
    {
        var cache = new RedisResultCache(new FixedReplyRedis(["5"]), new TestCodec());
        var failure = await Assert.ThrowsAsync<InvalidOperationException>(async () => await cache.LookupAsync(["a", "b"]));
        Assert.Contains("malformed", failure.Message, StringComparison.Ordinal);
    }

    private sealed class FailingRedis : IRedisScriptBackend
    {
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) =>
            throw new InvalidOperationException("connection refused");
    }

    private sealed class FailingAsyncRedis : IAsyncRedisScriptBackend
    {
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) =>
            throw new InvalidOperationException("connection refused");

        public Task<IReadOnlyList<string>> EvalAsync(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args,
            CancellationToken cancellationToken = default) =>
            Task.FromException<IReadOnlyList<string>>(new InvalidOperationException("connection refused"));
    }

    private sealed class FixedReplyRedis(IReadOnlyList<string> reply) : IRedisScriptBackend
    {
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args) => reply;
    }

    /// <summary>Completes batched calls only when the test says so, to prove the caller is not blocked meanwhile.</summary>
    private sealed class AsyncScriptRedis : IAsyncRedisScriptBackend
    {
        private readonly ScriptRedis _inner = new();
        private readonly Queue<Action> _pending = new();
        public int SyncCalls { get; set; }
        public int PendingCount => _pending.Count;

        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
        {
            SyncCalls++;
            return _inner.Eval(script, keys, args);
        }

        public Task<IReadOnlyList<string>> EvalAsync(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args,
            CancellationToken cancellationToken = default)
        {
            var completion = new TaskCompletionSource<IReadOnlyList<string>>(TaskCreationOptions.RunContinuationsAsynchronously);
            _pending.Enqueue(() => completion.SetResult(_inner.Eval(script, keys, args)));
            return completion.Task;
        }

        public void CompletePending()
        {
            while (_pending.Count > 0) _pending.Dequeue()();
        }
    }

    private sealed class TestCodec : IRedisResultCacheCodec
    {
        private static readonly Dictionary<string, CachedResult> _results = new();
        private static readonly Dictionary<string, ResultHandle> _handles = new();
        private static int _sequence;
        public string SerializeResult(CachedResult value)
        {
            var id = "result-" + ++_sequence; _results[id] = value; return id;
        }
        public CachedResult DeserializeResult(string payload) => _results[payload];
        public string SerializeHandle(ResultHandle value)
        {
            var id = "handle-" + ++_sequence; _handles[id] = value; return id;
        }
        public ResultHandle DeserializeHandle(string payload) => _handles[payload];
    }

    private sealed class ScriptRedis : IRedisScriptBackend
    {
        public int GetManyCalls { get; private set; }
        public int SetManyCalls { get; private set; }
        private readonly Dictionary<string, string> _values = new(StringComparer.Ordinal);
        private readonly Dictionary<string, (string Generation, string Payload)> _hashes = new(StringComparer.Ordinal);
        public IReadOnlyList<string> Eval(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
        {
            lock (_values)
            {
                if (script.Contains("for i = 2, #KEYS do", StringComparison.Ordinal) &&
                    script.Contains("reply[i]", StringComparison.Ordinal))
                {
                    GetManyCalls++;
                    _values.TryAdd(keys[0], args[0]);
                    var current = _values[keys[0]];
                    var reply = new List<string> { current };
                    for (var i = 1; i < keys.Count; i++)
                        reply.Add(_hashes.TryGetValue(keys[i], out var stored) && stored.Generation == current ? stored.Payload : "");
                    return reply;
                }
                if (script.Contains("for i = 2, #KEYS do", StringComparison.Ordinal) &&
                    script.Contains("ARGV[i + 2]", StringComparison.Ordinal))
                {
                    SetManyCalls++;
                    _values.TryAdd(keys[0], args[0]);
                    var current = _values[keys[0]];
                    if (current != args[1]) return ["0"];
                    for (var i = 1; i < keys.Count; i++) _hashes[keys[i]] = (current, args[i + 2]);
                    return [(keys.Count - 1).ToString(System.Globalization.CultureInfo.InvariantCulture)];
                }
                if (script.Contains("return {generation}", StringComparison.Ordinal))
                {
                    _values.TryAdd(keys[0], args[0]);
                    return [_values[keys[0]]];
                }
                if (script.Contains("local value = redis.call('HMGET', KEYS[2], 'generation', 'payload')", StringComparison.Ordinal))
                {
                    _values.TryAdd(keys[0], args[0]);
                    var generation = _values[keys[0]];
                    return [generation, _hashes.TryGetValue(keys[1], out var value) && value.Generation == generation ? value.Payload : ""];
                }
                if (script.Contains("if generation ~= ARGV[2] then return {'0'} end", StringComparison.Ordinal))
                {
                    _values.TryAdd(keys[0], args[0]);
                    var generation = _values[keys[0]];
                    if (generation != args[1]) return ["0"];
                    _hashes[keys[1]] = (generation, args[2]);
                    return ["1"];
                }
                if (script.Contains("redis.call('INCR', KEYS[1])", StringComparison.Ordinal))
                {
                    _values.TryAdd(keys[0], args[0]);
                    var next = long.Parse(_values[keys[0]]) + 1;
                    _values[keys[0]] = next.ToString(System.Globalization.CultureInfo.InvariantCulture);
                    return [next.ToString(System.Globalization.CultureInfo.InvariantCulture)];
                }
                if (script.Contains("redis.call('GET', KEYS[1]) or ''", StringComparison.Ordinal))
                    return [_values.GetValueOrDefault(keys[0], "")];
                if (script.Contains("redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])", StringComparison.Ordinal))
                {
                    _values[keys[0]] = args[0]; return ["1"];
                }
                throw new InvalidOperationException("Unexpected Redis script.");
            }
        }
    }
}
