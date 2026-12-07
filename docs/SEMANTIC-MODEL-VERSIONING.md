# Semantic model versioning

Foundgine distinguishes a model's human-facing release label from its content-derived integrity identity.

- **Label** (`v1`, `v2`, `2026-12`) is chosen by the application and is used to select a registered model.
- **Integrity identity** is `SemanticVersionSet.SemanticModelVersion`, derived from the frozen model's canonical contract fingerprint. It is used by approvals and execution evidence to detect contract changes.

The label is not an input to the contract fingerprint. Reusing a label while changing the model is valid during development; the integrity identity changes with the content. Conversely, two labels may identify identical model content and therefore have the same integrity identity.

## What the contract fingerprint covers

The fingerprint is a SHA-256 over a canonical, order-independent encoding of the model's semantic declarations: entities and their identity, fields (name, semantic type, capabilities, nullability, constraints), relationships, traversals, and aliases with their declared weights. For an enum field the type includes the enum's name **and its member names**, so adding, removing or renaming a member changes the fingerprint, while reordering the members does not. Persistence mapping, labels and CLR type identity are not part of it.

Upgrade note: models with enum fields have a different fingerprint than before this was added. Approvals bound to the old value, pinned attestation fingerprints and idempotency ledger scopes derived from it no longer match, so issue new approvals and update pinned values after upgrading. Models without enum fields keep their fingerprint.

### Canonical text (C# and Java produce the same fingerprint for the same model)

The two SDKs hash the same canonical text. The rules that decide it: identity values (entity, field, relationship, target, traversal) print as **unsigned** 64-bit decimals and sort unsigned; booleans print as `True`/`False`; scalar kinds print as the C# names (`String`, `Int32`, `Int64`, `Decimal`, `Boolean`, `DateTime`, `Guid`, `Bytes`); the capability byte prints unsigned (0 to 255); aliases sort case-insensitively by upper-cased code point, then ordinally (`DisplayName` before `Display_Name`); constraints sort by kind, value (ordinal), minimum and maximum (numeric, missing first); constraint bounds print as plain decimals without trailing zeros (`1.5`, never `1.50` or `1E-07`).

Upgrade note: **Java** fingerprints of every model changed (booleans and scalar kinds, and ids whose top bit is set). **C#** fingerprints only change for models with a constraint bound that has trailing zeros (`1.50m`) or a scale beyond five digits. Re-issue approvals bound to old Java fingerprints and update pinned values. Case folding beyond ASCII follows each platform's Unicode tables and is only guaranteed identical for ASCII names.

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

Labels follow one rule in both SDKs (`ModelVersionLabel` in C#, `ModelVersionLabel` in Java): 1 to 128 ASCII characters, letters, digits, `.`, `_` and `-`, starting with a letter or digit. Leading and trailing spaces are removed; any other character, including tabs, non-breaking spaces and non-ASCII letters, is rejected. Because the alphabet is ASCII, case-insensitive comparison does not depend on how each platform folds non-ASCII characters. Examples: `v1`, `2026-12`, `release_1.2`.

Upgrade note: earlier versions only limited the length and rejected control characters, so labels such as `v 1` or `release/2026` were accepted. They are now rejected when a model is registered or looked up. Rename such labels before upgrading; labels are not part of the contract fingerprint, so renaming does not change integrity identities.

Labels are case-insensitive for duplicate detection and lookup. A catalog with multiple models must have exactly one explicit default; a single-model catalog defaults to its only entry. Unknown labels fail closed. Catalog entries are immutable frozen model registrations and expose both the label and the computed `SemanticVersionSet`.

## Worked example: two Product versions in the Supply Chain Advanced sample

Both advanced samples build two Product contract versions from one shared structure; the versions differ only in the arguments of the Product overlay. Version 2 adds the `Goods` alias, widens the SKU pattern from 3-32 to 3-64 characters and caps `SafetyStock` at 100,000. Version 1 is the contract the sample served before versions existed, and its fingerprint is unchanged.

| | C# | Java |
|---|---|---|
| Overlay by version | `ConfigureProductV1()` / `ConfigureProductV2()` in `ProductConfiguration.cs`; `new SupplyChainModel(version)` | `configureProductV1()` / `configureProductV2()` in `ProductConfiguration.java`; `new SupplyChainFoundgineModel(version)` |
| Application model | `SupplyChainSemanticModel.Build(version)` | `SupplyChainSemanticModel.build(version)` |
| Intent service | `new SupplyChainIntentService(data, version)` | `new SupplyChainIntentService(data, auditLog, version)` |
| Host selection | configuration key `SupplyChain:ModelVersion` | environment variable `SUPPLYCHAIN_MODEL_VERSION` |
| Tests | `ProductVersioningTests` | `ProductVersioningTest` |

Registration under labels, as above:

```csharp
options.AddModel("v1", SupplyChainSemanticModel.Build(1), isDefault: true)
       .AddModel("v2", SupplyChainSemanticModel.Build(2));
```

```java
new FoundgineOptions()
    .addModel("v1", SupplyChainSemanticModel.build(1), true)
    .addModel("v2", SupplyChainSemanticModel.build(2));
```

The sample hosts serve one version per process, chosen by trusted host configuration, which is the selection boundary described below. Serving both from one process needs a trusted per-request route to the versioned catalog; the sample does not do that.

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

## Cross-SDK golden fingerprint

`Cross_sdk_golden_fingerprint_is_pinned` (C#) and `crossSdkGoldenFingerprint` (Java) build the same model and pin the same hash. Two properties of those tests are easy to break by accident:

- **Nullability must be spelled to match.** Java treats every non-primitive as nullable, so the C# side declares the nullable scalars as `T?` (`decimal?`, `Status?`, `bool?`, `DateTime?`) and only `Quantity` is non-null (Java `int`). A C# field declared as non-nullable `decimal` hashes differently from Java's `BigDecimal`.
- **The enum type name is part of the fingerprint.** Both tests declare the enum as `Status`, so renaming it in either one breaks the pin. Enum member names are C#-cased in both (`Open`, `Closed`).

Change the pinned value only together with a deliberate contract version bump, and change both SDKs' tests in the same commit.
