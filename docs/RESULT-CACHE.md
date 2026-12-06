# Authorized result cache

The result-cache contract is a Runtime concern in both language implementations. Core contains only `ResultCacheInfo`, the immutable metadata carried by `ExecutionResult`. Core has no cache interface, storage implementation, handle store, TTL policy or invalidation dependency.

## Local development

The default implementation is bounded and process-local. It is opt-in and disabled unless the application supplies an `IResultCache`.

C#:

```csharp
services.AddFoundgine(options =>
{
    options.ResultCache = new MemoryResultCache();
    options.ResultCacheTtl = TimeSpan.FromSeconds(30);
});
```

Java:

```java
var options = new FoundgineOptions()
    .model(model)
    .authorizationPolicy(policy)
    .resultCache(new MemoryResultCache())
    .resultCacheTtl(Duration.ofSeconds(30))
    .resultCacheMaxRows(1_000);
```

## Horizontally scaled deployments

For Kubernetes/KEDA deployments, use the Redis-backed implementation in `Foundgine.Providers.Redis` (C#) or `foundgine-providers` (Java). Every replica must be configured with the same Redis/Valkey/Garnet primary, key prefix, and compatible payload codec.

C#:

```csharp
var mux = await ConnectionMultiplexer.ConnectAsync(redisConnectionString);
var backend = new StackExchangeScriptBackend(mux);
var cache = new RedisResultCache(backend, applicationCacheCodec);
var sharedNamespace = Environment.GetEnvironmentVariable("FOUNDGINE_RESULT_CACHE_NAMESPACE")!;
var sharedHandleKey = Convert.FromBase64String(
    Environment.GetEnvironmentVariable("FOUNDGINE_RESULT_CACHE_HANDLE_KEY")!);
services.AddFoundgine(options =>
{
    options.ResultCache = cache;
    options.ResultCacheNamespace = sharedNamespace;
    options.ResultCacheHandleSecret = sharedHandleKey;
});
```

Java (Lettuce is an optional dependency):

```java
var commands = redisConnection.sync();
var backend = new LettuceScriptBackend(commands);
// For non-blocking batches use LettuceAsyncScriptBackend(redisConnection.async()) instead (see below).
var cache = new RedisResultCache(backend, applicationCacheCodec);
var sharedNamespace = System.getenv("FOUNDGINE_RESULT_CACHE_NAMESPACE");
var sharedHandleKey = Base64.getDecoder().decode(
    System.getenv("FOUNDGINE_RESULT_CACHE_HANDLE_KEY"));
var options = new FoundgineOptions()
    .resultCache(cache)
    .resultCacheNamespace(sharedNamespace)
    .resultCacheHandleSecret(sharedHandleKey);
```

Register the resulting `cache` through the normal Foundgine options/DI composition. The `applicationCacheCodec` implements `IRedisResultCacheCodec` in C# or `RedisResultCacheCodec` in Java. It serializes/deserializes `CachedResult` and `ResultHandle`. The codec is deliberately supplied by the host because application result values can contain provider-specific object graphs and polymorphic types; configure it explicitly rather than relying on unsafe default polymorphic deserialization. The C# and Java cache formats and canonical key/handle derivation are not interoperable by default. Keep distinct prefixes for C# and Java. Cross-language sharing would require a separately designed common wire format, canonical key derivation and handle protocol with dedicated parity tests; it is not provided by this implementation.

The default prefixes are `{foundgine:result-cache:csharp}:` and `{foundgine:result-cache:java}:`. They are intentionally distinct so a mixed-language fleet cannot accidentally deserialize the other runtime's payload format. Keep a Redis Cluster hash tag in any custom prefix so the keys participating in each Lua script occupy one cluster slot. Use a dedicated prefix per environment/application/tenant boundary as appropriate. Do not configure the same prefix for C# and Java unless a future cross-language protocol explicitly defines matching payload, key and handle formats.

### Distributed correctness

- **Results:** every lookup reads the current generation and the result for that generation in one Lua script.
- **Writes:** a result write compares the observed generation and stores only if it is still current, atomically.
- **Invalidation:** a mutation increments one shared generation key. Each result record carries the generation under which it was written; lookups return it only when it matches the current generation. This is O(1); old-generation records become unreachable and expire through their TTL. No `KEYS`/wildcard deletion is used. If the generation key is missing, Lua initializes it with a fresh random epoch rather than reusing zero, preventing key eviction from making old records visible again.
- **Handles:** handle records are stored centrally with TTL, so a handle created on one replica can be looked up on another.
- **Authority:** a handle is not authority. Fetching it still authenticates the supplied security context, checks the authority partition, and re-enters ordinary execution with a fresh warrant. Cache hits never replace warrant trust, replay, revocation, semantic resolution, authorization or execution-time revalidation.

Set `FoundgineOptions.ResultCacheNamespace` (C#) or `.resultCacheNamespace(...)` (Java) to the same stable, non-empty value on every replica. Also set `ResultCacheHandleSecret` / `.resultCacheHandleSecret(...)` to the same cryptographically random key of at least 32 bytes on every replica, sourced from a Kubernetes Secret or external secret manager. The options default to a random namespace and random HMAC key per engine, which is safe for local caches but deliberately prevents cross-replica result-key and handle reuse. The Redis cache does not distribute or manage signing secrets. For engines resolved through `IFoundgineVersionedRuntimeCatalog`, Foundgine derives an effective namespace and HMAC key from the model integrity fingerprint, so different model contracts do not share cache entries or portable handles. The effective namespace is the configured base namespace plus the model integrity identity; invalidation events must target that effective namespace. The ordinary default `IFoundgine` engine continues to use the base namespace directly. Without these shared settings, Redis alone is insufficient: result keys differ and handles issued by one replica will not validate on another. Rotate the shared key deliberately and coordinate the rollout; changing it invalidates outstanding handles signed with the previous key.

### Batched lookups and stores (C# and Java)

A host that serves many cacheable reads in one request (for example a GraphQL document with hundreds of root fields) can
read and write all their rows in one round trip. The contract is optional and parallel in both languages:

| | C# (`Foundgine.Runtime`) | Java (`com.foundgine.runtime.execution`) |
|---|---|---|
| Optional cache surface | `IAsyncResultCache` (`LookupAsync`, `StoreAsync`) | `IAsyncResultCache` (`lookupAsync`, `storeAsync`, returning `CompletableFuture`) |
| Result of a lookup | `ResultCacheLookup(Generation, Results)`, one slot per key, `null` = miss | `ResultCacheLookup(generation, results)`, same |
| Works with any cache | `cache.LookupBatchAsync(keys)` / `cache.StoreBatchAsync(entries, ttl, generation)` | `ResultCacheBatch.lookupBatchAsync(cache, keys)` / `storeBatchAsync(cache, entries, ttl, generation)` |
| Speculative read while authorizing | `ResultCachePrefetcher`, `ResultCachePrefetch.ResolveAsync` | `ResultCachePrefetcher`, `ResultCachePrefetch.resolve` |
| Non-blocking Redis backend | `IAsyncRedisScriptBackend` (`StackExchangeScriptBackend`) | `AsyncRedisScriptBackend` (`LettuceAsyncScriptBackend`) |

- A cache that does not implement `IAsyncResultCache` is still usable: the helpers read and write it key by key.
- `RedisResultCache` sends one Lua script per 100 keys (`BatchChunkSize` / `BATCH_CHUNK_SIZE`), all chunks concurrently,
  and with an asynchronous backend no thread waits for the server. The lookup reports the oldest generation any chunk
  saw, so a later store is rejected if an invalidation landed in between.
- `PropagatingResultCache` implements the batch surface with the same policy as single keys: a failing or suspect cache
  answers all misses with `UnavailableGeneration` / `UNAVAILABLE_GENERATION` and stores nothing.
- The prefetcher never bypasses authorization. It remembers, per request document, the keys an *authorized* earlier
  request produced and reads them speculatively. The speculative rows are used only if the current caller, after
  authentication and authorization, arrives at exactly the same keys against the same cache instance; otherwise they
  are discarded and the authorized keys are looked up normally.
- The engine itself does not call the batch surface; it is for hosts that issue many reads per request. The C#
  CoffeeBeanery benchmark API is the only user in this repository.
- C# honours a `CancellationToken` on the batch calls; the Java futures carry no cancellation parameter.

### Operations and failure policy

- Configure Redis TLS, authentication and ACLs; restrict access to the Foundgine cache key prefix.
- Use a primary endpoint for generation reads and writes; do not route generation reads to a lagging replica. Redis replication/failover can lose acknowledged writes depending on deployment and durability settings. If failover rolls the generation key back while retaining old result records, stale entries can become visible; use durability/consistency settings appropriate to your freshness requirement or a durable generation anchor when strict no-rollback semantics are required.
- Set bounded result/handle TTLs and monitor memory/evictions, latency, connection saturation and command errors.
- `RedisResultCache` itself surfaces backend failures; it does not silently treat them as cache misses. Wrap it in `PropagatingResultCache` (below) for an explicit fallback policy: a failing cache degrades to a miss, never to a hit, and never weakens authentication, authorization or warrant revocation failure behavior.
- The cache is an optimization. Writes performed outside Foundgine are visible after TTL expiry unless the application explicitly invokes invalidation.
- Approved executions are deliberately not cached. A cache hit returns the original evidence and receipt, not newly minted evidence or a new receipt.

### Measured local versus shared behaviour

One local scale-out experiment (3 December 2026, one machine, read-only repeated-query workload, 1 to 8 replicas) found no throughput advantage for the Redis-shared cache over a process-local one: shared was faster in 5 of 40 pairs and slower in 35 (median ratio 0.67), while its p99 was lower in all 8 cells at concurrency 32 with batch 1 or 10. Hit rates were near 100% in both modes, so the workload did not test a cache larger than one process, TTL expiry or mutations. On consistency, which that run did not measure: with the shared cache all replicas stay in sync because an invalidation is one generation bump visible to every replica before the mutation returns, while process-local caches are not in sync across replicas and converge only through an invalidation event or TTL expiry (see Read-after-write below). Treat the choice as one of consistency and capacity, not throughput, and measure your own workload. Details and limits: [CoffeeBeanery benchmark README](../src/csharp/benchmarks/CoffeeBeanery.Performance/README.md).

## Cross-replica invalidation with any cache and any broker

The cache provider and the messaging provider are independent choices. Core and Runtime reference neither Redis nor a
broker; they define the contracts and the lifecycle, and each provider plugs in through a public interface.

| Concern | Contract (Runtime) | Provided implementations | Add your own by |
|---|---|---|---|
| Cache storage | `IResultCache` | `MemoryResultCache`, `RedisResultCache` | implementing `IResultCache` |
| Failure policy, invalidation fan-out | `PropagatingResultCache` | the wrapper itself | wrapping any `IResultCache` |
| Sending an invalidation | `IResultCacheInvalidationPublisher` | `OutboxResultCacheInvalidationPublisher` (Providers) | implementing the one-method interface |
| Durable, retried delivery | `IFoundgineGatewayOutbox` / `IFoundgineOutboxPublisher` | `PostgresOutbox`, `FoundgineOutboxDispatcher` | a broker adapter implementing `IFoundgineOutboxPublisher` (Kafka, RabbitMQ, ...) |
| Receiving | `PropagatingResultCache.ApplyRemote` | `ResultCacheInvalidationConsumer` (Providers) | calling the consumer from your broker subscription |

This change ships no Kafka, RabbitMQ or SQL Server adapter. A deployment with Redis for the cache, Kafka for events and
PostgreSQL for the outbox needs only a Kafka `IFoundgineOutboxPublisher` and a subscription that calls
`ResultCacheInvalidationConsumer.Handle`.

```csharp
var cache = new PropagatingResultCache(
    new RedisResultCache(backend, codec),
    new OutboxResultCacheInvalidationPublisher(postgresOutbox),
    cacheNamespace: sharedNamespace,
    replicaId: Environment.GetEnvironmentVariable("POD_NAME"));
var options = new FoundgineOptions { ResultCache = cache, ResultCacheNamespace = sharedNamespace /* ... */ };
// in the broker subscription of every replica:
var consumer = new ResultCacheInvalidationConsumer(cache);
consumer.Handle(message); // idempotent by event id; throws to request redelivery
```

Behavior:

- **Authorization is unchanged.** The engine authenticates, verifies the warrant and authorizes before it consults the
  cache. A cache outage degrades to a miss; it never produces a hit.
- **`InvalidateAll` never throws.** A committed write is never failed by the cache. If the inner cache cannot be
  invalidated the wrapper becomes *suspect*: reads miss and nothing is stored until a later invalidation succeeds, which
  it retries itself at most once per heal interval (default one second).
- **Idempotent consumption.** Events carry a unique id; `ApplyRemote` remembers recently applied ids (bounded) and
  reports `Duplicate`. An id is remembered only after the invalidation succeeded, so a failed apply is retried.
- **Own events.** The origin replica ignores its own event only if its local invalidation succeeded.
- **Read-after-write.** With a shared inner cache (Redis) the generation bump completes before the mutation returns, so
  a read on any replica afterwards misses. With replica-local caches, other replicas converge when the event arrives;
  staleness until then is bounded by `ResultCacheTtl`. Choose a shared cache when read-after-write is required.
- **Shared inner cache and events.** The event is then a durable confirmation. Subscribe all replicas in one consumer
  group, or pass a no-op publisher if you do not want it. Applying it on every replica is correct but bumps the
  generation once per replica and lowers the hit rate under heavy writes.
- **Payload.** `foundgine-result-cache-invalidation-v1` carries only version, event id, namespace, origin replica, an
  origin-applied flag and a timestamp, never rows, keys or identity. It is capped at 2,048 bytes and verified against
  `src/conformance/result-cache-invalidation.json` in both languages.

Verification status: unit and in-process tests cover the wrapper, the wire format and ten simulated replicas through
the real outbox dispatcher. Kafka, RabbitMQ, Redis, PostgreSQL and KEDA multi-pod behavior are not exercised by these
tests; run the checks under "Verification required before production" against your own infrastructure.

## Responsibilities

| Layer | Responsibility |
|---|---|
| Core | `ResultCacheInfo`, `ExecutionResult.Cache` |
| Runtime | `IResultCache`, invalidation contract, memory implementation and handle execution |
| Providers.Redis / foundgine-providers | Redis-backed cache implementation and Redis script backend |
| Application | Redis connection, payload codec, namespace, TTL and shared handle-signing configuration |

## Verification required before production

Run the full .NET and Maven builds, then run live Redis tests with at least two independently constructed cache instances (ideally in separate processes/containers). Verify cross-instance result reads, cross-instance handle reads, global invalidation, stale in-flight write rejection, TTL expiry, Redis restart/failover behavior and shared signing-key configuration. The current repository change adds the distributed implementation; it does not claim those live multi-process tests have been executed in this environment.
