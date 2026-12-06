# Versioned runtime lifecycle and resource ownership

Foundgine versioned runtime catalogs admit executions by semantic model label. Callers that need retirement guarantees must use `Acquire`/`acquire` and hold the returned lease for the complete request or mutation lifetime.

## Resource ownership

The runtime factory creates the version-owned execution engine. The catalog retains one engine per registered version. When a version is retired, the catalog first verifies that admission has stopped and all local execution leases have drained. It then disposes the engine when it implements `IDisposable` (.NET) or `AutoCloseable` (Java), removes the engine from its cache, and marks the version `RETIRED`.

The engine factory is the appropriate composition boundary for version-specific provider resources: construct the engine together with its version-scoped provider/session resources and expose their lifetime through the engine's disposal contract. Do not share a mutable provider/session between version engines unless that provider explicitly guarantees safe cross-version isolation.

If disposal fails, the catalog leaves the version in `RETIRING` and retains the engine reference. The host can investigate the failure and retry retirement; the catalog does not report a successfully retired version while its owned resources may still be live.

## Lifecycle states

- `ACTIVE`: new resolutions and execution leases are accepted.
- `RETIRING`: new resolutions and leases are rejected; already acquired leases may finish.
- `RETIRED`: all tracked local leases drained and owned engine resources were disposed.

Raw `Get`/`get` engine references remain available for compatibility, but their use is not tracked. A host requiring a strict drain guarantee must use leases exclusively for work that can overlap retirement.

## Multi-replica deployments

The runtime now accepts an optional `IFoundgineVersionLifecycleCoordinator` / `IFoundgineVersionLifecycleCoordinator` SPI. The SPI defines the atomic operations a shared provider must implement: acquire, renew and release a lease; begin retirement; read the authoritative state and lease count; and complete retirement only after the cluster-wide lease count reaches zero. Every lease carries a fencing epoch. Retirement closes new admission and advances the epoch; leases admitted before retirement may renew using their original epoch while draining, but no new lease can be acquired.

`InMemoryFoundgineVersionLifecycleCoordinator` is a single-process reference implementation for tests and local development only. For Redis/Valkey/Garnet deployments, `RedisFoundgineVersionLifecycleCoordinator` is available in both `Foundgine.Providers.Redis` and `foundgine-providers`. It uses atomic Lua scripts, Redis-authoritative time, per-version Redis Cluster hash tags, collision-resistant caller-supplied lease IDs, and fail-closed behavior. A database-backed coordinator remains an alternative-provider extension point, not an implementation included in this checkpoint. Hosts must renew leases for work that can exceed the configured lease duration (two minutes by default in the catalog). A failed renewal means the caller has lost its lease and must stop before performing further protected work.

Example composition (the shared coordinator is supplied by the host):

```csharp
var catalog = new FoundgineVersionedRuntimeCatalog(models, engineFactory, sharedCoordinator);
using var lease = catalog.Acquire("v2");
if (!lease.Renew()) throw new InvalidOperationException("Version lease was lost.");
// Execute the request through lease.Engine while the lease is held.
```

```java
var catalog = new FoundgineVersionedRuntimeCatalog(models, engineFactory, sharedCoordinator, Duration.ofMinutes(2));
try (var lease = catalog.acquire("v2")) {
    if (!lease.renew()) throw new IllegalStateException("Version lease was lost.");
    // Execute the request through lease.engine() while the lease is held.
}
```

The catalog rejects raw `Get`/`get` resolution when the coordinator reports a non-active state, but raw engine references remain untracked. Strict retirement requires lease-only execution. The Redis provider coordinates lifecycle metadata but does not itself enforce fencing at the protected mutation boundary; merely carrying an epoch in a runtime lease does not fence a stale process from making writes. End-to-end mutation fencing remains outstanding and must be implemented by the mutation provider or a transactionally enforced write guard.

## Mutation recovery

A runtime lease tracks the local lifetime of the request/mutation execution and, when a shared coordinator is configured, a renewable distributed lease. It does not resolve an `IN_DOUBT` mutation. Mutation ledger reconciliation remains a separate operation and must complete against the original version's schema/provider configuration before operators remove that version's recovery dependencies. Do not delete or recycle a version-scoped ledger namespace while records remain `STARTED` or `IN_DOUBT`.

## PostgreSQL distributed lifecycle provider

The Providers module includes `PostgresFoundgineVersionLifecycleCoordinator` in C# and Java. It implements the Runtime lifecycle coordinator contract without introducing a PostgreSQL dependency into Runtime. Apply `PostgresFoundgineVersionLifecycleMigrator` before serving traffic, and configure the supplied `NpgsqlDataSource` (C#) or `DataSource` (Java) to target the writable primary.

The provider serializes admission, renewal, release, and retirement on a per-version row lock. Lease expiration is evaluated using PostgreSQL `clock_timestamp()`, and lease records are durable rows keyed by `(version_key, lease_id)`. Existing leases may renew while a version is `RETIRING`, but new leases are rejected. Retirement completion deletes expired lease records and refuses to mark a version retired while any unexpired lease remains. Database errors fail closed.

PostgreSQL HA durability still depends on the deployment's primary failover and synchronous replication policy. Do not route lifecycle reads or writes to a read replica. The coordinator's fencing epoch is lifecycle metadata; this provider alone does **not** fence arbitrary application writes. Mutation executors must validate the epoch at the database mutation/commit boundary before stale-replica write protection can be claimed.

The Java integration test is opt-in via `FOUNDGINE_POSTGRES_JDBC_URL`. Run the provider test suite against a writable PostgreSQL instance to exercise cross-instance admission and retirement.

## Locking and multi-replica behaviour (versioned runtime catalog)

The catalog guards its local state (engines, in-flight counts, local lifecycle state) with one lock, and **never holds it across a coordinator call**. A slow or unreachable Redis or PostgreSQL therefore delays only the request that needs it; it cannot stall resolution of other versions or cache hits. Acquiring a lease reserves a local in-flight slot first, then asks the coordinator to admit it (the coordinator rejects a version that is not active, atomically), and frees the slot if that fails. A retirement running at the same moment cannot dispose the engine while a lease acquisition is pending.

With a coordinator configured, the coordinator is the single source of truth for state, epoch and lease count. `BeginRetirement`/`beginRetirement` is idempotent and may be called on any replica; `CompleteRetirement`/`completeRetirement` reads the epoch from the coordinator's snapshot, so a replica that did not start the retirement can still finish it, and a replica that finds the cluster already retired releases only its own engine. A replica with a local in-flight execution refuses to dispose until that execution ends. Local state never overrides the coordinator: it only prevents this process from admitting work earlier than the coordinator would.

Releasing a lease is best effort. If the coordinator is unreachable, `Dispose()`/`close()` does not throw (a failure in a `using`/`try-with-resources` would mask the real result of the request). The lease then expires on the coordinator's clock, which only delays retirement. Pass `onLeaseReleaseFailure` (C#) or the five-argument constructor (Java) to log these failures.

With a coordinator, leases are renewed automatically by a background heartbeat (default: one third of the lease duration; `heartbeatInterval`, zero disables). `IsHeld`/`isHeld()` is true only while the last confirmed renewal is inside its local validity window; a refused renewal or an outage longer than the window loses the lease (`LostToken` in C#, `lostSignal()` in Java). The Redis coordinator fails closed when the state of an initialized version goes missing; a coordinator that loses its entire dataset (a Redis restart without persistence) still cannot be detected by the coordinator alone.

