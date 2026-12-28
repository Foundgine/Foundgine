# Foundgine.Providers.Redis

<!-- foundgine-intro:start -->
## About Foundgine

[Foundgine](https://foundgine.io/) lets AI or any caller ask your business while your data rules stay in control. It is open source. The server side runs on .NET and Java. This is one part of the [Foundgine repository](https://github.com/Foundgine/Foundgine/blob/main/README.md).

**Start here:** run the [.NET starter](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain/README.md).

### What Foundgine can do

The whole project offers the following. This package may provide only part of it; see the [full capability list](https://github.com/Foundgine/Foundgine/blob/main/README.md#capabilities).

- **Describe your business:** Models, fields, relationships and everyday names, in fluent code or YAML (.NET, Java); Semantic model versioning, and versioned runtimes that drain before retiring (.NET, Java); Code and contract generation from YAML (`foundgine-codegen`); you still write entity classes and host the API (Python tool for .NET, Java); Project setup command line (`init`, `generate`) (.NET); Build-time source generators and annotation processing (AOT-friendly) (.NET, Java).
- **Understand a request:** Discover what the current caller may ask for (.NET, Java); Match words to what you described, and ask for clarification instead of guessing (.NET, Java); Optional search-backed matching with Elasticsearch/OpenSearch or PostgreSQL pgvector (.NET, Java); PostgreSQL `pg_search` and Apache AGE retrieval (experimental) (.NET, Java).
- **Control access:** Identity supplied by your application; field, row and tenant rules checked on each request (.NET, Java); Signed, short-lived, single-use warrants with revocation (.NET, Java); Human approval for changes, including a second person (off unless you require it) (.NET, Java); Limits on request size and complexity (.NET, Java); Keycloak sign-in integration (.NET, Java).
- **Read and change data:** Reads with filtering, sorting, paging, related records and totals (support varies by provider) (.NET, Java); Changes with dry run, approved execution, safe retries (idempotency) and recovery (.NET, Java); Data providers: SQL, in-memory, and EF Core (.NET) or JPA (Java) (.NET, Java); Opt-in cache for authorized results, in process or in Redis/Valkey/Garnet (.NET, Java).
- **Connect callers:** HTTP, GraphQL and MCP endpoints (.NET, Java); AI agent integrations: Microsoft Agent Framework (.NET); AI agent and framework integrations: LangChain4j and Spring Boot (Java); Client SDKs that call a Foundgine server (Python, TypeScript, WebAssembly).
- **Run across systems:** Long-running workflows on Temporal, with approval steps (.NET, Java); One answer assembled from several services (federation) (.NET, Java); Event store and outbox for reliable delivery (.NET, Java); Change data capture over Kafka with Debezium (.NET); Records of decisions and audit events you can check (.NET, Java).
<!-- foundgine-intro:end -->

Shared warrant replay protection and monotonic warrant revocation for horizontally scaled Foundgine hosts. Implements
`ISecurityWarrantReplayStore` with one `SET key 1 NX PX ttl` per consumed warrant, and
`ISecurityWarrantRevocationStore` with atomic Lua-backed revocation records and a shared monotonic sequence.
Works with Redis, Valkey and Microsoft Garnet (Redis protocol, built on FASTER).

```csharp
var mux = await ConnectionMultiplexer.ConnectAsync("garnet:6379,syncTimeout=1000");
builder.Services.AddFoundgine(o =>
{
    o.WarrantReplayStore = new RedisSecurityWarrantReplayStore(new StackExchangeReplayBackend(mux));
    // ...
});
```

- **Fails closed.** An unreachable server or error reply throws `InvalidOperationException`; the request is denied.
  Set `syncTimeout` so a hung server cannot block requests, and run the server replicated if an outage must not stop traffic.
- **Bounded storage.** Entries expire at warrant expiry plus one minute of clock-skew grace.
- **No raw nonces stored.** Keys are `prefix + SHA-256(warrantId 0x1F nonce)`, identical to the file store and the Java
  `RedisSecurityWarrantReplayStore`. Use one `keyPrefix` per environment on a shared server.
- Persistence matters: a server that loses data on restart forgets consumed nonces. Enable AOF/persistence (or accept
  that the replay window reopens for warrants still inside their lifetime).

## Shared warrant revocation

Register a shared revocation store alongside the replay store:

```csharp
var mux = await ConnectionMultiplexer.ConnectAsync("redis:6379,syncTimeout=1000");
builder.Services.AddSingleton<ISecurityWarrantRevocationStore>(
    _ => new RedisSecurityWarrantRevocationStore(new StackExchangeScriptBackend(mux)));
```

- **Atomic mutation.** One Lua script writes the warrant identity record, digest index, and increments the global
  revocation sequence. Repeated revocation attempts advance the observation sequence while preserving the first
  immutable record, matching the core in-memory store semantics.
- **Cluster-compatible keys.** All script keys include the same `{warrant-revocations}` hash tag and therefore share
  one Redis Cluster slot. The configurable prefix should still be unique per environment/application.
- **Fail closed.** Sequence reads, revocation lookups, and writes throw on Redis errors; callers must deny the request.
- **Execution race detection.** Core warrant validation brackets all leaf/ancestor lookups with the monotonic sequence.
  A revocation that races those reads causes validation to fail; execution snapshots detect later sequence changes.
- **Durability boundary.** Redis primary operations are serialized, but asynchronous replication can lose acknowledged
  writes during failover depending on server configuration. Enable persistence and choose replication acknowledgement
  and failover settings appropriate to the threat model. This provider does not claim consensus-level durability or
  a bounded replication-lag guarantee.

The live integration tests run when `FOUNDGINE_REDIS` is set. They cover cross-instance visibility, idempotent records,
monotonic sequencing, and concurrent distinct revocations.

## Readiness and rollback detection

`RedisSecurityWarrantRevocationStore.Probe()` performs one bounded Lua round trip that reads the
sequence and verifies a temporary write/read/delete on the configured Redis primary. Use it for
readiness (not liveness): if it throws, do not route warrant-backed traffic to that host. The probe
key has a five-second expiry as a cleanup backstop.

Each store instance also remembers the highest revocation sequence it has observed. If a later
primary read returns a lower value, the store fails closed with a sequence-regression error. This
is a process-local rollback detector; it does **not** protect a newly started process that has no
prior high-water mark, and it cannot recover revocation records lost by Redis. After a detected
regression, keep the affected host out of service until the Redis state is restored or an operator
performs a controlled recovery.

For production deployments, configure and test all of the following against the actual Redis
version and topology:

- AOF or equivalent persistence, with an fsync policy selected for the acceptable loss window.
- Replicas in separate failure domains and an explicit failover policy.
- `min-replicas-to-write` and `min-replicas-max-lag` where supported; these reduce exposure but do
  not provide consensus or prove that a particular write reached a replica.
- Monitoring for replication offset/lag, persistence health, failover events, and sequence
  regressions.
- A recovery procedure that compares/restores the authoritative revocation state before traffic
  is re-enabled. Never reset the sequence to make a failed health check pass.

The provider deliberately does not claim consensus durability, linearizability across failover,
or a bounded revocation-loss window. Redis `WAIT`/replication acknowledgements are not currently
part of the provider contract. A successful `Probe()` establishes primary read/write availability
at that moment only; it is not evidence of replica durability.

## Durable cross-process rollback anchor

For deployments that need a newly started host to detect Redis state rollback, wrap the Redis store with
`AnchoredSecurityWarrantRevocationStore` and provide an `ISecurityWarrantRevocationEpochAnchor` implementation:

```csharp
var dataSource = NpgsqlDataSource.Create(postgresConnectionString);
PostgresSecurityWarrantRevocationEpochAnchorMigrator.Apply(dataSource);
services.AddFoundginePostgresWarrantRevocationEpochAnchor(dataSource);

// Resolve ISecurityWarrantRevocationEpochAnchor from DI and compose it with the Redis store.
ISecurityWarrantRevocationEpochAnchor durableAnchor =
    serviceProvider.GetRequiredService<ISecurityWarrantRevocationEpochAnchor>();
ISecurityWarrantRevocationStore revocations = new AnchoredSecurityWarrantRevocationStore(
    new RedisSecurityWarrantRevocationStore(new StackExchangeScriptBackend(mux)), durableAnchor);
```

The anchor contract remains in Core and is consumed by the Redis provider; the concrete PostgreSQL implementation lives in `Foundgine.Providers`. It must be shared by every host and atomically advance
`max(current, sequence)`, and durably commit before returning. A successful `Revoke` is not returned to its caller
until that sequence is anchored. On reads, the wrapper compares Redis with the durable high-water mark before and
after the revocation lookup. A Redis sequence below the anchor, an anchor outage, or a concurrent anchor advance
causes a fail-closed exception. This closes the fresh-process gap in the process-local high-water detector, provided
the configured anchor really has the documented durability and consistency properties.

Do not implement the anchor using process memory, a local ephemeral file, or the same Redis primary whose rollback it
is intended to detect. A relational implementation should use a single-row monotonic update (for example, an atomic
`GREATEST`/conditional update inside a committed transaction) and a strongly consistent read. `Foundgine.Providers` now includes `PostgresSecurityWarrantRevocationEpochAnchor`, its explicit migrator, and a readiness
health check. The PostgreSQL data source must target the writable primary. Its transactional upsert uses
`GREATEST` and `synchronous_commit=on`; surviving primary failover still requires a correctly configured synchronous
replication/fencing policy.

## Distributed semantic-version lifecycle

`RedisFoundgineVersionLifecycleCoordinator` implements `IFoundgineVersionLifecycleCoordinator` for hosts that must coordinate
version admission and execution leases across replicas. Register the same known version set and environment-specific prefix
on every replica:

```csharp
var coordinator = new RedisFoundgineVersionLifecycleCoordinator(
    new StackExchangeScriptBackend(mux), ["v1", "v2"], "foundgine:production:");
services.AddSingleton<IFoundgineVersionLifecycleCoordinator>(coordinator);
```

**Fail-closed state.** The first operation on a version writes an `initialized` marker next to its state. If the state is later missing, incomplete or malformed, every operation fails closed rather than treating the version as `ACTIVE`. State names are upper-case and shared with the Java SDK (legacy mixed-case values are still read). Losing the whole dataset, marker included, is not detectable; configure persistence/replication accordingly.


The coordinator uses one atomic Lua operation per lifecycle action and Redis `TIME` as the lease clock. Each version is
assigned a SHA-256-derived Redis Cluster hash tag, so the keys touched by an individual script share one slot while
independent versions can occupy different slots. Admission is rejected after retirement begins; leases acquired before
retirement can renew with their original lease epoch until they release or expire. Completion prunes expired leases and
refuses to retire while any live distributed lease remains. Unknown versions and backend failures fail closed.

This provider coordinates lease metadata; it does not itself fence a database write. Mutation execution must validate the
lease/fencing token at the write boundary (or through a transactionally enforced provider guard) before committing. Redis
replication and persistence are operational durability boundaries: this implementation does not claim consensus durability
or guaranteed survival of acknowledged state across asynchronous failover. Configure persistence, replication, failover,
monitoring and recovery according to the deployment threat model. Live integration tests run when `FOUNDGINE_REDIS` is set.
