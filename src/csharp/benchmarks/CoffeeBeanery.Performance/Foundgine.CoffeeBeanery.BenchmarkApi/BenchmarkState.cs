using Foundgine.Runtime;
using Foundgine.Core.Execution;
using StackExchange.Redis;

namespace Foundgine.CoffeeBeanery.BenchmarkApi;

/// <summary>
/// The per-replica (process-local) caches. They can be swapped for empty ones so every measurement starts from the
/// same state. When several replicas run behind a load balancer, a reset reaches only the replica that received the
/// HTTP call, so <see cref="EpochWatcher"/> propagates it through Redis.
/// </summary>
internal sealed class BenchmarkCaches
{
    private MemoryProviderPlanCache _planCache = new();
    private MemoryResultCache _localResultCache = new(maxEntries: 4096);

    private DocumentCache _documents = new();
    private ResultCachePrefetcher _prefetcher = new(maxKeys: 16_384);

    internal MemoryProviderPlanCache PlanCache => Volatile.Read(ref _planCache);
    internal DocumentCache Documents => Volatile.Read(ref _documents);
    internal ResultCachePrefetcher Prefetcher => Volatile.Read(ref _prefetcher);
    internal MemoryResultCache LocalResultCache => Volatile.Read(ref _localResultCache);

    internal void Clear()
    {
        Volatile.Write(ref _planCache, new MemoryProviderPlanCache());
        Volatile.Write(ref _localResultCache, new MemoryResultCache(maxEntries: 4096));
        Volatile.Write(ref _documents, new DocumentCache());
        Volatile.Write(ref _prefetcher, new ResultCachePrefetcher(maxKeys: 16_384));
    }
}

/// <summary>
/// Polls a Redis counter ("epoch"). Bumping it (POST /stats/reset?clearCache=true on any replica) makes every replica
/// drop its process-local caches within one poll interval. Polling is off the request path on purpose: a per-request
/// Redis round trip would itself distort the numbers the cache experiment is trying to measure.
/// </summary>
internal static class EpochWatcher
{
    internal const string EpochKey = "bench:epoch";
    private static readonly TimeSpan Interval = TimeSpan.FromMilliseconds(200);

    internal static void Start(IConnectionMultiplexer redis, BenchmarkCaches caches, CancellationToken stopping)
    {
        _ = Task.Run(async () =>
        {
            var db = redis.GetDatabase();
            long seen = 0;
            try
            {
                var initial = await db.StringGetAsync(EpochKey);
                seen = initial.TryParse(out long first) ? first : 0;
            }
            catch { /* retry in loop */ }

            while (!stopping.IsCancellationRequested)
            {
                try
                {
                    await Task.Delay(Interval, stopping);
                    var raw = await db.StringGetAsync(EpochKey);
                    var current = raw.TryParse(out long parsed) ? parsed : 0;
                    if (current != seen)
                    {
                        seen = current;
                        caches.Clear();
                    }
                }
                catch (OperationCanceledException) { }
                catch { /* Redis hiccup: try again next tick */ }
            }
        }, stopping);
    }

    internal static void Bump(IConnectionMultiplexer redis) => redis.GetDatabase().StringIncrement(EpochKey);
}

/// <summary>
/// Counters for the cache benchmark. Without Redis they are process-local (single API instance, as before). With
/// Redis they are accumulated in memory and added to shared counters every 100 ms, so counting costs the request path
/// nothing and /stats on any replica reports the totals for ALL replicas (other replicas may lag by one interval).
///
/// requests/misses/hits/hitRate keep their original meaning (provider-plan cache), so older loaders keep working.
/// resultHits/resultMisses/resultHitRate describe the result cache (modes "local" and "shared").
/// All of them count logical queries: a batch of N root fields counts N.
/// prefetchReused counts HTTP requests whose speculative cache read (started before authentication) was used.
/// </summary>
internal static class CacheStats
{
    private static readonly string[] Names =
        ["requests", "planMisses", "resultHits", "resultMisses", "resultErrors", "resultSkipped", "prefetchReused"];

    private static IDatabase? _db;
    private static Timer? _flush;
    private static readonly long[] Local = new long[7]; // totals without Redis, unflushed deltas with it

    internal static void UseRedis(IConnectionMultiplexer redis)
    {
        _db = redis.GetDatabase();
        _flush = new Timer(static _ => Flush(), null, TimeSpan.FromMilliseconds(100), TimeSpan.FromMilliseconds(100));
    }

    internal static void RecordRequest(int count = 1) => Add(0, count);
    internal static void RecordMiss() => Add(1, 1);          // provider-plan cache miss (compile happened)
    internal static void RecordResultHit(int count) => Add(2, count);
    internal static void RecordResultMiss(int count) => Add(3, count);
    internal static void RecordResultError() => Add(4, 1);   // Redis/codec failure: request fell back to PostgreSQL
    internal static void RecordResultSkipped() => Add(5, 1); // too many rows, or an unsupported value type
    internal static void RecordPrefetchReused() => Add(6, 1);

    private static void Add(int index, int count)
    {
        if (count != 0) Interlocked.Add(ref Local[index], count);
    }

    private static void Flush()
    {
        if (_db is null) return;
        for (var i = 0; i < Local.Length; i++)
        {
            var delta = Interlocked.Exchange(ref Local[i], 0);
            if (delta == 0) continue;
            try { _db.StringIncrement("bench:stats:" + Names[i], delta, CommandFlags.FireAndForget); }
            catch (RedisException) { Interlocked.Add(ref Local[i], delta); }
        }
    }

    internal static void Reset()
    {
        for (var i = 0; i < Local.Length; i++) Interlocked.Exchange(ref Local[i], 0);
        _db?.KeyDelete(Names.Select(n => (RedisKey)("bench:stats:" + n)).ToArray());
    }

    private static long[] Read()
    {
        if (_db is null)
        {
            var copy = new long[Local.Length];
            for (var i = 0; i < Local.Length; i++) copy[i] = Interlocked.Read(ref Local[i]);
            return copy;
        }

        Flush();
        var values = _db.StringGet(Names.Select(n => (RedisKey)("bench:stats:" + n)).ToArray());
        return values.Select(v => v.TryParse(out long l) ? l : 0L).ToArray();
    }
    internal static object Snapshot()
    {
        var v = Read();
        var requests = v[0];
        var planMisses = v[1];
        var planHits = Math.Max(0, requests - planMisses);
        var resultLookups = v[2] + v[3];
        return new
        {
            instance = Environment.MachineName,
            aggregated = _db is not null,
            requests,
            misses = planMisses,
            hits = planHits,
            hitRate = requests == 0 ? 0.0 : (double)planHits / requests,
            resultHits = v[2],
            resultMisses = v[3],
            resultHitRate = resultLookups == 0 ? 0.0 : (double)v[2] / resultLookups,
            resultErrors = v[4],
            resultSkipped = v[5],
            prefetchReused = v[6]
        };
    }
}
