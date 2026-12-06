# Semantic model versioning

Foundgine distinguishes a model's human-facing release label from its content-derived integrity identity.

- **Label** (`v1`, `v2`, `2026-12`) is chosen by the application and is used to select a registered model.
- **Integrity identity** is `SemanticVersionSet.SemanticModelVersion`, derived from the frozen model's canonical contract fingerprint. It is used by approvals and execution evidence to detect contract changes.

The label is not an input to the contract fingerprint. Reusing a label while changing the model is valid during development; the integrity identity changes with the content. Conversely, two labels may identify identical model content and therefore have the same integrity identity.

## Registration

C#:

```csharp
services.AddFoundgine(options => options
    .AddModel("v1", erpModelV1)
    .AddModel("v2", erpModelV2, isDefault: true));

var catalog = provider.GetRequiredService<IFoundgineModelCatalog>();
var selected = catalog.Get("v2");
```

Java:

```java
var options = new FoundgineOptions()
    .addModel("v1", erpModelV1, false)
    .addModel("v2", erpModelV2, true);

var catalog = options.buildModelCatalog();
var selected = catalog.get("v2");
```

Labels are case-insensitive for duplicate detection and lookup. A catalog with multiple models must have exactly one explicit default; a single-model catalog defaults to its only entry. Unknown labels fail closed. Catalog entries are immutable frozen model registrations and expose both the label and the computed `SemanticVersionSet`.

## Runtime selection boundary

The model catalog stores immutable registrations; the versioned runtime catalog is the per-request engine router. A trusted host-selected label resolves the corresponding frozen model registration and creates/caches its engine independently. The selected engine is not inferred from caller-controlled payload fields. The host must route a trusted version selection (for example, a configured API route or tenant deployment setting) to the versioned catalog.

Do not share approvals, result handles, or mutation idempotency state across versions unless the relevant identity is explicitly bound to the integrity fingerprint.

## Version-specific runtime resolution

When multiple named models are registered, the hosting layer also exposes
`IFoundgineVersionedRuntimeCatalog`. Resolve an engine by the trusted model label
at the application boundary:

```csharp
var runtimes = services.GetRequiredService<IFoundgineVersionedRuntimeCatalog>();
var engine = runtimes.Get("v2");
var result = await engine.ExecuteAsync(request, cancellationToken: ct);
```

Java exposes the same capability through `IFoundgineVersionedRuntimeCatalog#get`.
The catalog creates each engine lazily and caches it by label. Each engine is
constructed against that registration's frozen model and contract snapshot;
its own model fingerprint and frozen contract snapshot. The default plan-cache
namespace and result-handle secret are generated per engine. If an application
explicitly configures shared cache namespaces or handle secrets, it must ensure
those shared settings remain safely partitioned across model versions. Unknown
labels fail before an engine is created.

The label must come from trusted host routing (for example, a configured API
route or tenant deployment setting). Do not accept a caller-supplied label as
proof of authorization. Authorization is still evaluated by the selected
engine for every operation.

Each `FoundgineModelRegistration` can carry its own authorization policy, mutation schema, and mutation execution provider. The versioned mutation catalog resolves those dependencies from the selected registration and fails closed if any required mutation configuration is missing; it does not fall back to a host-level mutation schema/provider or authorization policy. The ordinary `IFoundgine` service continues to resolve the explicitly selected default model.

For engines resolved through `IFoundgineVersionedRuntimeCatalog`, a configured
shared result-cache namespace is further partitioned by the model integrity
identity, and the configured HMAC handle key is deterministically derived into
a model-specific key. This keeps cache entries and portable handles isolated
between model contracts while preserving cross-replica consistency when the
same base namespace and secret are configured. The default `IFoundgine`
registration retains the ordinary configured namespace/key behaviour. Cache
invalidation consumers must use the effective version-scoped namespace for a
versioned engine; do not publish invalidations using only the unpartitioned
base namespace.


## Version retirement and execution draining

The versioned runtime catalog provides an admission lifecycle and explicit execution leases in both C# and Java:

1. `BeginRetirement(label)` changes `Active` to `Retiring`. New `Get`/`Acquire` resolutions fail closed; repeating the transition while already retiring is idempotent.
2. Requests that need a drain guarantee must use `Acquire(label)` (or `AcquireDefault`) and hold the returned lease for the full request/work lifetime. C# leases implement `IDisposable`; Java leases implement `AutoCloseable`.
3. `CompleteRetirement(label)` refuses to retire while any acquired execution lease remains. After all leases are disposed/closed, it changes `Retiring` to `Retired` and releases the cached engine reference.

`GetLifecycleState(label)` reports `Active`, `Retiring`, or `Retired`; `GetInFlightCount(label)` exposes the current lease count for operational drain checks. A lease is idempotently releasable. Retired labels remain in the immutable model catalog for audit/identity lookup, but new resolutions fail closed and labels cannot be reactivated.

C#:

```csharp
using var lease = runtimes.Acquire("v2");
var result = await lease.Engine.ExecuteAsync(request, cancellationToken: ct);
```

Java:

```java
try (var lease = runtimes.acquire("v2")) {
    var result = lease.engine().executeAsync(request, context, cancellationToken);
}
```

The host must ensure every execution path that requires drain guarantees uses leases. Legacy `Get` returns a raw engine reference for compatibility and does not track its lifetime; `CompleteRetirement` cannot account for work performed through such an unleased reference. A host should route new traffic away, call `BeginRetirement`, wait for `GetInFlightCount(label)` to reach zero, and then call `CompleteRetirement`.

An optional `IFoundgineVersionLifecycleCoordinator` can be injected into the runtime catalog. It defines shared atomic admission, renewable expiring leases, fencing epochs and cluster-wide retirement completion. The supplied `InMemoryFoundgineVersionLifecycleCoordinator` is only a local reference implementation; Redis/Valkey/Garnet (`RedisFoundgineVersionLifecycleCoordinator`) and PostgreSQL coordinators are provided for multi-replica deployments. The Redis coordinator writes an `initialized` marker on first use and then fails closed (instead of reverting to `ACTIVE`, epoch 1) if a version's state is later missing, incomplete or malformed, for example after eviction or manual deletion; lifecycle transitions only move forward and the epoch only increases. Loss of the entire Redis dataset, marker included, cannot be detected by Redis alone, so use persistence/replication suited to lifecycle operations. State names are stored upper-case and shared by the Java and C# SDKs; legacy mixed-case values are still read. Existing leases may renew while a version is `RETIRING`, using the epoch with which they were acquired, so long-running work can drain without reopening admission. New leases are rejected. With a coordinator, each lease is renewed automatically by a background heartbeat (every one third of the lease duration by default; set the catalog's `heartbeatInterval` to change it, or to zero to disable it and call `lease.Renew()` / `lease.renew()` yourself). A lease counts as held (`IsHeld` / `isHeld()`) only while the last confirmed renewal is inside its local validity window. It is lost when the coordinator refuses a renewal or when no renewal is confirmed in time, including a hung renewal call; the C# `LostToken` is cancelled and the Java `lostSignal()` completes, and long-running work should observe them and stop. Loss is final. Brief coordinator outages are tolerated while the window lasts. A lost lease must cause protected work to stop; end-to-end fencing at mutation providers is not implemented yet.

The mutation catalog also exposes `Acquire(label)`/`AcquireDefault()`, returning a mutation engine lease that holds the matching runtime admission lease. Hold it through the complete mutation operation, including provider execution and durable ledger finalization. Do not use raw `Get` for mutation work that must participate in retirement draining.

Per-version authorization, mutation schema and mutation provider configuration are represented on each model registration. The remaining production gaps are distributed coordinator implementations (Redis/database), automatic lease renewal, fencing enforcement at the actual mutation provider boundary, and full C#/.NET 10 plus Java 27 CI verification. See `VERSIONED-RUNTIME-LIFECYCLE.md` for the exact limitations.
