using System.Globalization;
using System.Security.Cryptography;
using System.Text;

using Foundgine.Runtime;

namespace Foundgine.Providers.Redis;

/// <summary>
/// Serializes cache payloads for Redis. Supply a serializer configured for the application's
/// ExecutionResult and SemanticRequest type graph; cache entries are never deserialized from
/// untrusted client input.
/// </summary>
public interface IRedisResultCacheCodec
{
    string SerializeResult(CachedResult result);
    CachedResult DeserializeResult(string payload);
    string SerializeHandle(ResultHandle handle);
    ResultHandle DeserializeHandle(string payload);
}

/// <summary>
/// Redis/Valkey/Garnet-backed result cache shared by independently scaled Foundgine replicas.
/// Generation reads, result reads, generation-fenced writes and invalidation are atomic Lua operations.
/// Batched lookups and stores (<see cref="IAsyncResultCache"/>) use one script call per <see cref="BatchChunkSize"/>
/// keys, issued concurrently, and do not block a thread when the backend is an <see cref="IAsyncRedisScriptBackend"/>.
/// </summary>
/// <remarks>
/// All keys use the same Redis Cluster hash tag. Result keys are scoped by generation, so invalidation
/// is an O(1) generation increment; obsolete entries expire by TTL. The Redis backend must target the
/// authoritative primary (not a lagging replica). A shared Redis namespace and compatible codec are
/// required for replicas to exchange entries.
/// </remarks>
public sealed class RedisResultCache : IAsyncResultCache
{
    public const string DefaultKeyPrefix = "{foundgine:result-cache:csharp}:";
    private const string GenerationScript = """
        local generation = redis.call('GET', KEYS[1])
        if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
        return {generation}
        """;
    private const string GetResultScript = """
        local generation = redis.call('GET', KEYS[1])
        if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
        local value = redis.call('HMGET', KEYS[2], 'generation', 'payload')
        if not value[2] or value[1] ~= generation then return {generation, ''} end
        return {generation, value[2]}
        """;
    private const string SetResultScript = """
        local generation = redis.call('GET', KEYS[1])
        if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
        if generation ~= ARGV[2] then return {'0'} end
        redis.call('HSET', KEYS[2], 'generation', generation, 'payload', ARGV[3])
        redis.call('PEXPIRE', KEYS[2], ARGV[4])
        return {'1'}
        """;
    // KEYS[1] generation, KEYS[2..n] results. Reply: generation, then one payload (or '') per result key.
    private const string GetManyScript = """
        local generation = redis.call('GET', KEYS[1])
        if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
        local reply = {generation}
        for i = 2, #KEYS do
          local value = redis.call('HMGET', KEYS[i], 'generation', 'payload')
          if value[2] and value[1] == generation then reply[i] = value[2] else reply[i] = '' end
        end
        return reply
        """;
    // KEYS[1] generation, KEYS[2..n] results. ARGV: seed, observed generation, ttl ms, one payload per result key.
    private const string SetManyScript = """
        local generation = redis.call('GET', KEYS[1])
        if not generation then generation = ARGV[1]; redis.call('SET', KEYS[1], generation) end
        if generation ~= ARGV[2] then return {'0'} end
        for i = 2, #KEYS do
          redis.call('HSET', KEYS[i], 'generation', generation, 'payload', ARGV[i + 2])
          redis.call('PEXPIRE', KEYS[i], ARGV[3])
        end
        return {tostring(#KEYS - 1)}
        """;
    private const string InvalidateScript = """
        if not redis.call('GET', KEYS[1]) then redis.call('SET', KEYS[1], ARGV[1]) end
        redis.call('INCR', KEYS[1])
        return {redis.call('GET', KEYS[1])}
        """;
    private const string GetHandleScript = "return {redis.call('GET', KEYS[1]) or ''}";
    private const string SetHandleScript = "redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2]); return {'1'}";

    private readonly IRedisScriptBackend _backend;
    private readonly IRedisResultCacheCodec _codec;
    private readonly string _prefix;
    private readonly string _generationKey;

    public RedisResultCache(IRedisScriptBackend backend, IRedisResultCacheCodec codec,
        string keyPrefix = DefaultKeyPrefix)
    {
        _backend = backend ?? throw new ArgumentNullException(nameof(backend));
        _codec = codec ?? throw new ArgumentNullException(nameof(codec));
        ArgumentException.ThrowIfNullOrWhiteSpace(keyPrefix);
        if (!keyPrefix.Contains('{') || !keyPrefix.Contains('}'))
            throw new ArgumentException("Redis Cluster-compatible key prefixes must contain a shared hash tag, e.g. {foundgine:result-cache}:", nameof(keyPrefix));
        _prefix = keyPrefix;
        _generationKey = _prefix + "generation";
    }

    public long Generation => ParseLong(Run(GenerationScript, [_generationKey], [NewGenerationSeed()]), "generation");

    public bool TryGetResult(string key, out CachedResult result)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(key);
        var reply = Run(GetResultScript, [_generationKey, ResultKey(key)], [NewGenerationSeed()]);
        if (reply.Count != 2) throw new InvalidOperationException("Redis result cache returned a malformed result lookup.");
        if (reply[1].Length == 0) { result = null!; return false; }
        result = _codec.DeserializeResult(reply[1]);
        if (result.ExpiresAt <= DateTimeOffset.UtcNow) { result = null!; return false; }
        return true;
    }

    public bool TrySetResult(string key, Foundgine.Core.Execution.ExecutionResult result, TimeSpan ttl, long observedGeneration)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(key);
        ArgumentNullException.ThrowIfNull(result);
        if (ttl <= TimeSpan.Zero) return false;
        var now = DateTimeOffset.UtcNow;
        var payload = _codec.SerializeResult(new CachedResult(result, now, now + ttl));
        var reply = Run(SetResultScript, [_generationKey, ResultKey(key)],
            [NewGenerationSeed(), observedGeneration.ToString(CultureInfo.InvariantCulture), payload, Milliseconds(ttl)]);
        return First(reply) == "1";
    }

    /// <summary>Keys per script call, so a very large batch cannot monopolise the single-threaded server.</summary>
    public const int BatchChunkSize = 100;

    public async Task<ResultCacheLookup> LookupAsync(IReadOnlyList<string> keys,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(keys);
        if (keys.Count == 0) return new ResultCacheLookup(Generation, []);

        var chunks = new List<Task<IReadOnlyList<string>>>();
        for (var start = 0; start < keys.Count; start += BatchChunkSize)
        {
            var scriptKeys = new List<string> { _generationKey };
            for (var i = start; i < Math.Min(keys.Count, start + BatchChunkSize); i++)
            {
                ArgumentException.ThrowIfNullOrWhiteSpace(keys[i]);
                scriptKeys.Add(ResultKey(keys[i]));
            }

            chunks.Add(RunAsync(GetManyScript, scriptKeys, [NewGenerationSeed()], cancellationToken));
        }

        var replies = await Task.WhenAll(chunks).ConfigureAwait(false);
        var results = new CachedResult?[keys.Count];
        var generation = long.MaxValue;
        var offset = 0;
        foreach (var reply in replies)
        {
            var expected = Math.Min(BatchChunkSize, keys.Count - offset);
            if (reply.Count != expected + 1)
                throw new InvalidOperationException("Redis result cache returned a malformed batch lookup.");
            // The oldest generation seen: if an invalidation landed between chunks, later stores are rejected.
            generation = Math.Min(generation, ParseLong(reply, "generation"));
            for (var i = 0; i < expected; i++)
            {
                if (reply[i + 1].Length == 0) continue;
                var cached = _codec.DeserializeResult(reply[i + 1]);
                if (cached.ExpiresAt > DateTimeOffset.UtcNow) results[offset + i] = cached;
            }

            offset += expected;
        }

        return new ResultCacheLookup(generation, results);
    }

    public async Task<int> StoreAsync(IReadOnlyList<ResultCacheEntry> entries, TimeSpan ttl, long observedGeneration,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(entries);
        if (ttl <= TimeSpan.Zero || entries.Count == 0) return 0;

        var now = DateTimeOffset.UtcNow;
        var chunks = new List<Task<IReadOnlyList<string>>>();
        for (var start = 0; start < entries.Count; start += BatchChunkSize)
        {
            var scriptKeys = new List<string> { _generationKey };
            var args = new List<string>
            {
                NewGenerationSeed(), observedGeneration.ToString(CultureInfo.InvariantCulture), Milliseconds(ttl)
            };
            for (var i = start; i < Math.Min(entries.Count, start + BatchChunkSize); i++)
            {
                scriptKeys.Add(ResultKey(entries[i].Key));
                args.Add(_codec.SerializeResult(new CachedResult(entries[i].Result, now, now + ttl)));
            }

            chunks.Add(RunAsync(SetManyScript, scriptKeys, args, cancellationToken));
        }

        var replies = await Task.WhenAll(chunks).ConfigureAwait(false);
        return replies.Sum(reply => int.Parse(First(reply), CultureInfo.InvariantCulture));
    }

    public bool TryGetHandle(string token, out ResultHandle handle)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(token);
        var reply = Run(GetHandleScript, [HandleKey(token)], []);
        var payload = First(reply);
        if (payload.Length == 0) { handle = null!; return false; }
        handle = _codec.DeserializeHandle(payload);
        if (handle.ExpiresAt <= DateTimeOffset.UtcNow) { handle = null!; return false; }
        return true;
    }

    public void SetHandle(string token, ResultHandle handle, TimeSpan ttl)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(token);
        ArgumentNullException.ThrowIfNull(handle);
        if (ttl <= TimeSpan.Zero) return;
        var payload = _codec.SerializeHandle(handle with { ExpiresAt = DateTimeOffset.UtcNow + ttl });
        _ = Run(SetHandleScript, [HandleKey(token)], [payload, Milliseconds(ttl)]);
    }

    public void InvalidateAll() => _ = ParseLong(Run(InvalidateScript, [_generationKey], [NewGenerationSeed()]), "invalidation generation");

    private string ResultKey(string key) => _prefix + "result:" + Hash(key);
    private string HandleKey(string token) => _prefix + "handle:" + Hash(token);
    private static string Hash(string value) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(value))).ToLowerInvariant();
    private static string NewGenerationSeed()
    {
        var seed = BitConverter.ToInt64(RandomNumberGenerator.GetBytes(sizeof(long))) & ((1L << 52) - 1);
        return Math.Max(1L, seed).ToString(CultureInfo.InvariantCulture);
    }
    private static string Milliseconds(TimeSpan ttl) => Math.Max(1L, (long)Math.Ceiling(ttl.TotalMilliseconds)).ToString(CultureInfo.InvariantCulture);
    private static string First(IReadOnlyList<string> reply) => reply.Count > 0 ? reply[0] : throw new InvalidOperationException("Redis result cache returned an empty reply.");
    private static long ParseLong(IReadOnlyList<string> reply, string field) =>
        long.TryParse(First(reply), NumberStyles.Integer, CultureInfo.InvariantCulture, out var value) && value >= 0
            ? value : throw new InvalidOperationException($"Redis result cache returned an invalid {field}.");

    private async Task<IReadOnlyList<string>> RunAsync(string script, IReadOnlyList<string> keys,
        IReadOnlyList<string> args, CancellationToken cancellationToken)
    {
        try
        {
            return _backend is IAsyncRedisScriptBackend asynchronous
                ? await asynchronous.EvalAsync(script, keys, args, cancellationToken).ConfigureAwait(false)
                : _backend.Eval(script, keys, args);
        }
        catch (Exception ex) when (ex is not OperationCanceledException)
        {
            throw new InvalidOperationException("Distributed result cache unavailable.", ex);
        }
    }

    private IReadOnlyList<string> Run(string script, IReadOnlyList<string> keys, IReadOnlyList<string> args)
    {
        try { return _backend.Eval(script, keys, args); }
        catch (Exception ex) { throw new InvalidOperationException("Distributed result cache unavailable.", ex); }
    }
}
