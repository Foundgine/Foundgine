# Implementation plan: declarative distributed model platform (YAML → generated models, EF Core, sync, Kafka, Redis)

Status: IN PROGRESS. Phase 1 slice 1 is done in the Python reference only (see `docs/architecture/yaml-configuration-platform.md`: schema, semantic rules, shared platform fixtures). Remaining in Phase 1: C# and Java compilers, Supply Chain sample migration, file-level error locations. Phases 2-10 not started. Builds on the YAML v1 contract (`IMPLEMENTATION-PLAN-yaml-v1-core.md`, `docs/architecture/yaml-configuration-v1.md`)
and on checkpoints 16–20 in `docs/implementation/archive/OUTSTANDING-WORK-2026-12-11.md` (generated CRM persistence/EF storage, generated Advanced Supply Chain semantic and
authorization configuration).

Core rule: **YAML defines the model; Foundgine compiles and operates it. C# and Java define capabilities; YAML declares instances of them.**

## 1. Goal

A developer adds a semantic YAML model plus its integration, runs one command, and gets a running model with:

- an atomic, locally owned entity (or a locally persisted projection for a composite model);
- generated `Semantics.Configuration` (replacing hand-written classes such as `BusinessUnitConfiguration.cs`);
- **generated EF Core scaffolding: entity classes, strongly typed ids and converters, `IEntityTypeConfiguration<T>` per entity, the
  service's `DbContext`, a design-time factory, and migrations** (JPA entities, `orm.xml` and Flyway migrations on the Java side);
- repository, identity map and API (open intent) registration;
- a transactional outbox, a Kafka publisher, Kafka consumers with an inbox, and origin filtering;
- composite synchronization (snapshot plus incremental events, reconciliation);
- Redis as the cache and pod runtime-state layer (never the source of truth).

```bash
foundgine validate  supply-chain/supply-chain.yaml
foundgine compile   supply-chain/supply-chain.yaml     # canonical IR + fingerprint
foundgine generate all supply-chain/supply-chain.yaml  # models, semantics, efcore, messaging, sync, cache, registration
foundgine verify    supply-chain/supply-chain.yaml     # generated files match the IR; EF model has no pending changes
foundgine migrate   supply-chain/supply-chain.yaml     # explicit; never run by generate
```

## 2. Where the repo stands today (baseline)

| Area | Today | Gap |
|---|---|---|
| YAML contract | v1 `models[]` + `integrations[]` + `assets[]` + `authorization.yaml`, include merge, fingerprint (C#, Java, Python reference) | No `type: atomic/composite`, ownership, service, events, sync, cache sections; no column-level storage facts (length, precision, FKs) for Supply Chain |
| Semantic config | `scripts/generate-supply-chain-semantic-config.py` → `SupplyChainSemanticConfiguration.g.cs` / `.java` | Persistence + identity map still hand-written per model (`Semantics/Configuration/*Configuration.cs`, 17 files) |
| Authorization | `scripts/generate-supply-chain-authorization.py` → both languages | Done; keep |
| EF Core | `Foundgine.Providers.EntityFrameworkCore`: `FoundgineDbContext` derives the EF model reflectively from metadata (`FluentEfModel.Apply`); `FoundgineEfOptions.AddMap/ConfigureEntity/Customize` | No generated entities, `DbContext`, `IEntityTypeConfiguration<T>`, design-time factory or migrations for Supply Chain |
| CRM precedent | `src/enterprise/scripts/generate-persistence-model.py` → `CrmPersistence.g.cs` + `CrmStorage.g.cs` (tables, keys, lengths, checks, indexes, FKs) | Script is CRM-specific; not driven by a shared IR; no migrations |
| Java precedent | ERP `persistence.yaml` → generated `META-INF/orm.xml` | No generated JPA entity classes or migrations |
| Database | `samples/.../Database/Program.cs` creates the schema with hand-written DDL that **does not match** the semantic model tables (no `business_units`, `companies`, ...) | Replace with generated migrations; keep seeding separate |
| Messaging / sync / Redis | Mutation ledger, Redis ledger and recovery lease store exist; stitch evidence/outbox contracts exist for workflows | No generated per-model outbox/inbox, Kafka topics, consumers, composite projections, pod state |

Generators are Python scripts today. The target is a `foundgine` CLI (C# dotnet tool and Java CLI) running against one canonical IR. The
Python scripts remain the reference implementation and drift oracle until both CLIs reproduce their output byte-for-byte.

## 3. Target architecture

```
YAML (models · integrations · assets · authorization · services · runtime)
        │
        ▼
Foundgine configuration compiler: parse → validate → resolve → normalize → fingerprint
        │
        ▼
Canonical Model IR (JSON, language-neutral, deterministic)
        │
   ┌────┴─────┐
   ▼          ▼
C# generator   Java generator
(EF Core)      (JPA)
   │          │
   ▼          ▼
Generated runtime per service: entity · EF/JPA mapping · DbContext · migrations · semantics · repository ·
outbox/inbox · Kafka publisher/consumers · sync engine · Redis cache/pod state · registration
```

Separation of concerns (unchanged from YAML v1): the **model** is the pure contract (meaning, properties, relationships, dimensions,
operations, security); the **integration** owns provider configuration (table, columns, indexes, identity, EF/JPA storage facts,
operation policies); the **service/runtime** files own ownership, topics, subscriptions and cache.

## 4. YAML additions (part of the one v1 contract: `schemaVersion` stays `1`, no new version)

### 4.1 Model type and ownership (`models/*.yaml`)

```yaml
models:
- name: BusinessUnit
  version: v1
  type: atomic                 # atomic | composite
  ownership: { service: businessunit-api }
  properties:
  - { name: Id,        type: int32,  classification: identifier }
  - { name: CompanyId, type: int32,  references: Company@v1 }
  - { name: Name,      type: string }
```

### 4.2 Storage facts on the db integration (`integrations/*.yaml`)

These are the facts EF Core and JPA need and that today live in hand DDL or hand fluent code.

```yaml
integrations:
- id: business-unit-v1-db
  kind: db
  model: BusinessUnit@v1
  db:
    connectionRef: supplychain-postgres
    schema: public
    table: business_units
    key: [Id]
    identity: { strategy: identity-map, scope: unit-of-work }
    columns:
      Id:        { name: id, valueGeneration: identity }
      CompanyId: { name: company_id, required: true }
      Name:      { name: name, maxLength: 200, required: true }
    concurrency: { property: Version, column: row_version }   # optional; required for sync version checks
    indexes:
    - { name: ix_business_units_company_id, properties: [CompanyId] }
    foreignKeys:
    - { name: fk_business_units_company, properties: [CompanyId], references: Company@v1, onDelete: restrict }
    checks: []
  operations:
    businessunit.read: { timeout: 5s, retry: { maxAttempts: 2, initialDelay: 100ms, maxDelay: 1s } }
```

### 4.3 Services, events, sync and cache (`services/*.yaml`, `runtime/kafka.yaml`, `runtime/redis.yaml`)

```yaml
services:
- id: warehouse-profile-api
  persistence: { asset: warehouse-profile-postgres, dbContext: WarehouseProfileDbContext }
  owns: [WarehouseProfile@v1]
  events: { topic: foundgine.api.warehouse-profile.events, publishing: transactional-outbox }
  runtimeTopic: foundgine.api.warehouse-profile.runtime
  subscriptions:
  - { model: Warehouse@v1,    from: warehouse-api,    consumerGroup: warehouse-profile-api }
  - { model: BusinessUnit@v1, from: businessunit-api, consumerGroup: warehouse-profile-api }
  composition:
    model: WarehouseProfile@v1
    initialLoad: snapshot
    incremental: events
    deletionPropagation: true
    reconciliation: { enabled: true, interval: 15m }
  cache: { provider: redis, strategy: refresh-after-commit, key: "foundgine:cache:{service}:{model}:{id}" }
```

Compiler rules: every model has exactly one owning service; every service declares one persistence asset (one `DbContext` per service,
never a shared database); every subscription references an existing model and an owning service; composite sources must be models other
services own; no composite dependency cycles; topic names follow `foundgine.api.{service}.events|runtime`.

## 5. Phases

Each phase ends with a whole-repo checkpoint and a green verification gate.

### Phase 1: YAML platform extension specification (1–2 weeks)
- JSON schema, Python reference (`tools/yaml-pipeline/yaml_contract.py`), shared fixtures (valid and invalid) for every section above.
- Migrate the Advanced Supply Chain sample (C# and Java) to the platform constructs, adding storage facts for all 17 models from the current hand-written
  `*Configuration.cs` files and the domain records.
- **Accept:** fixtures pass in Python, C# and Java; references, ownership, FK targets and cycles are rejected with file + YAML path.

### Phase 2: Canonical IR and compiler (2–3 weeks)
- Emit `CompiledDomain` IR JSON: models, typed ids, properties with CLR/Java type mapping, storage (columns, keys, indexes, FKs, checks,
  concurrency), services, topics, subscriptions, composition graph, cache, plus the fingerprint (include order canonicalized unless
  it changes semantics).
- Golden IR fixtures shared by all three compilers.
- **Accept:** identical YAML yields byte-identical IR in Python, C# and Java; diagnostics name the file and YAML path.

### Phase 3: Model, semantic and EF Core scaffolding generation (C#) (3 weeks)

This phase removes the hand-written `Semantics/Configuration/*Configuration.cs` files **and** produces the EF Core scaffolding.

Generated per service (all files `*.g.cs`, `// <auto-generated />`, partial where extension is useful):

```
Generated/
├── Domain/
│   ├── Ids.g.cs                           # readonly record struct BusinessUnitId(int Value) ...
│   └── BusinessUnit.g.cs                  # partial entity; properties, navigations, Version
├── Semantics/Configuration/
│   ├── BusinessUnitConfiguration.g.cs     # .Persistence<BusinessUnit>(...).IdentityMap<BusinessUnit>()
│   └── SupplyChainSemanticConfiguration.g.cs
├── Persistence/
│   ├── Configurations/
│   │   └── BusinessUnitEntityConfiguration.g.cs   # IEntityTypeConfiguration<BusinessUnit>
│   ├── Conversions/
│   │   └── TypedIdConverters.g.cs         # ValueConverter<BusinessUnitId,int> ... + ConfigureConventions
│   ├── BusinessUnitDbContext.g.cs         # partial : FoundgineDbContext, DbSet<T> per owned/projected entity
│   ├── BusinessUnitDbContextFactory.g.cs  # IDesignTimeDbContextFactory<T> for dotnet ef
│   ├── BusinessUnitRepository.g.cs
│   └── Infrastructure/
│       └── MessagingTables.g.cs           # outbox, inbox, sync checkpoint entities + configs (Phases 5–7)
└── Registration/
    └── BusinessUnitServiceExtensions.g.cs
```

EF Core scaffolding rules:
1. **Entities.** Generated from model properties. Identifier properties become strongly typed ids (the sample's current
   `readonly record struct XxxId(int Value)` style). References become FK properties of the target's id type plus navigations when the
   model declares the relationship. Entities stay plain domain types: no Foundgine or EF attributes.
2. **Value converters.** One `ValueConverter` per typed id, registered in `ConfigureConventions` (`Properties<BusinessUnitId>().HaveConversion<...>()`),
   so keys, FKs and queries translate without per-property code.
3. **`IEntityTypeConfiguration<T>` per entity.** `ToTable(table, schema)`, `HasKey`, column names, `IsRequired`, `HasMaxLength`,
   `HasPrecision`, `ValueGeneratedOnAdd`/identity, `IsRowVersion`/concurrency token, `HasIndex(...).IsUnique().HasDatabaseName(...)`,
   `HasOne/WithMany/HasForeignKey/OnDelete/HasConstraintName`, `HasCheckConstraint`. Reuse the emit logic proven in
   `generate-persistence-model.py` (`CrmStorage.g.cs`), moved onto the IR.
4. **`DbContext` per service.** `partial class XxxDbContext : FoundgineDbContext`, one `DbSet<T>` per owned or projected entity, plus
   the outbox/inbox/checkpoint sets. `OnFoundgineModelCreated` calls `ApplyConfiguration` for each generated configuration, then
   `partial void OnModelCreatingPartial(ModelBuilder)` for hand-written additions. A context contains only entities the service owns or
   projects; upstream models a composite reads are projected, never mapped to another service's tables.
5. **One source of truth with Foundgine metadata.** `FoundgineDbContext` currently derives the EF model reflectively from metadata
   (`FluentEfModel.Apply`). For generated services the generated configurations are authoritative: register them through
   `FoundgineEfOptions` (`AddMaps(GeneratedOrmMaps.CreateAll())` plus the generated `Customize`), and skip reflective derivation for
   those entities so nothing is configured twice. Both the Foundgine persistence metadata and the EF configuration come from the same IR,
   and a generated test asserts that each EF entity's table, columns and key equal the Foundgine metadata.
6. **Design-time factory.** `IDesignTimeDbContextFactory<XxxDbContext>` resolves the connection string from the asset's
   `connectionStringRef` via an environment variable (never from YAML), so `dotnet ef migrations add` and `dotnet ef dbcontext optimize`
   run without the host.
7. **Compiled model (AOT/startup).** Optional per service (`efcore: { compiledModel: true }`): `foundgine generate efcore` runs
   `dotnet ef dbcontext optimize` and registers it with `UseModel(...)`, consistent with the repo's AOT path.
8. **Never overwrite hand-written code.** Only `*.g.cs` under `Generated/` is written; a file without the generated header is never
   touched; `foundgine verify` fails if a generated file was edited.

Java equivalent (Phase 10): generated JPA entities and typed-id `AttributeConverter`s, `orm.xml` (extending the ERP generator), a
Spring Data repository per entity, and Flyway migrations.

- **Accept:** `foundgine generate models|efcore` on the Advanced Supply Chain sample deletes the 17 hand-written
  `*Configuration.cs` persistence/identity classes; the generated `DbContext` builds; a test that compares the EF model with the
  Foundgine metadata passes; regeneration with no YAML change produces no diff.

### Phase 4: Local persistence runtime and migrations (2–3 weeks)
- `foundgine generate migrations` runs `dotnet ef migrations add <Name> --context <Service>DbContext` against the generated context;
  migrations are generated by EF, committed and reviewed. Foundgine does not write migration SQL itself.
- CI gate: `dotnet ef migrations has-pending-model-changes` per service (YAML changed but no migration → fail).
- `foundgine migrate` applies migrations (or emits an idempotent script with `dotnet ef migrations script --idempotent` for
  deployment). It is never run implicitly by `generate`.
- Retire the hand DDL in `Database/Program.cs`; it becomes a seeder that runs after migrations. Extensions such as `pg_trgm` and the
  trigram index are declared in the asset/integration YAML and emitted as migration operations.
- Generic `IModelRuntime<T>` (`GetAsync/SaveAsync/DeleteAsync`) over the generated repository, identity map scoped to the unit of
  work, optimistic concurrency through the concurrency token.
- **Accept:** an empty PostgreSQL database reaches the full schema with `foundgine migrate`; an atomic model reads and writes with no
  hand-written configuration.

### Phase 5: Transactional outbox and Kafka publishing (2 weeks)
- Standard envelope: `id, type, schemaVersion, model{name,version}, origin{serviceId,instanceId}, aggregate{id,version},
  correlationId, causationId, timestamp, data`.
- Outbox table in the service `DbContext` (generated entity + configuration + migration); outbox row written in the same EF transaction
  (`SaveChanges` interceptor) as the entity change; background publisher; partition key = aggregate id.
- One topic per service: `foundgine.api.{service}.events`; events carry model name and version for selective consumption.
- Reuse the mutation ledger idempotency/evidence contracts where they overlap.
- **Accept:** an entity change and its outbox row commit atomically; a publisher crash and restart publishes without loss; duplicates are safe.

### Phase 6: Kafka consumers, inbox and origin filtering (2–3 weeks)
- Consumers generated from `subscriptions`; one consumer group per independently maintained service/workflow; pods of one service share
  the group.
- Origin filtering by **instance**: discard when `instanceId` equals the current pod; process when the service matches but the pod
  differs (cross-pod sync); otherwise process per subscription policy.
- Inbox table in the same `DbContext`; inbox row + local update in one transaction; aggregate version check (stale → skip; gap → park
  and reconcile); retries and DLQ.
- **Accept:** duplicates cause no double update; own-pod events are ignored and other-pod events applied; consumer restart resumes.

### Phase 7: Composite model engine (3–4 weeks)
- Dependency graph from `composition`; projection entity + EF configuration + migration generated in the composite service context.
- Initial snapshot via the source service's open intent endpoint (paged, checkpointed), then incremental events from the recorded offset;
  sync checkpoint table per source.
- Deletion propagation, per-source version tracking, scheduled reconciliation against snapshots, sync health checks.
- When the projection changes, the composite publishes its own event through its own outbox.
- First composite: `WarehouseProfile` (Warehouse + BusinessUnit), then `SupplierSupplyProfile`.
- **Accept:** a fresh composite service bootstraps from snapshot, stays current from Kafka, and survives missed events via reconciliation.

### Phase 8: Redis cache and pod runtime state (1–2 weeks)
- Keys: `foundgine:cache:{service}:{model}:{id}`, `foundgine:runtime:{service}:{instanceId}` (hash + TTL heartbeat),
  `foundgine:runtime:{service}:instances`, `foundgine:model:{service}:{model}:version`.
- Cache refresh or invalidation only **after** commit (retryable); Redis loss never loses authoritative data; no Redis Pub/Sub for sync.
- Runtime-state events on `foundgine.api.{service}.runtime` (registration, health, config/model version, cache invalidation).
- **Accept:** stopped pods expire; cache invalidation is safe across pods; flushing Redis changes latency only.

### Phase 9: Auto-registration (1–2 weeks)
- Generated `AddXxxService()` wires the `DbContext` factory (`AddFoundgineEf`), repositories, identity map, semantics, authorization,
  outbox publisher, consumers, sync engine, Redis, health/readiness checks and the open intent endpoint (no per-operation endpoints).

```csharp
builder.Services.AddFoundgine()
    .AddGeneratedService<WarehouseProfileService>(builder.Configuration);   // everything above, generated
```

- **Accept:** host `Program.cs` contains no model-specific registration.

### Phase 10: CLIs and Java generator (3–4 weeks)
- `foundgine` C# dotnet tool and Java CLI over the same IR; commands: `init, validate, inspect, graph, compile, generate
  {models|semantics|efcore|persistence|migrations|messaging|synchronization|cache|registration|all}, migrate, fingerprint, diff, verify`.
- Java generator: JPA entities, converters, `orm.xml`, repositories, Flyway migrations, Spring Kafka/Redis wiring.
- Cross-language conformance: same IR → equivalent schema (compare the migrated PostgreSQL catalogs), identical event envelopes and topic names.
- Retire the Python generators once both CLIs reproduce their output (keep them as test oracles until then).

## 6. Cross-cutting requirements
- **Determinism:** same YAML → same IR → same generated bytes; fingerprint in every generated header.
- **Reliability:** at-least-once delivery, effectively-once processing (outbox, inbox, versions); partition by aggregate id.
- **Transactions:** entity, outbox, inbox and projection writes share one `DbContext` transaction; Redis only after commit.
- **Security:** service authentication, authorized subscriptions, authorization YAML applied to projections too; red-team tests extended
  to consumers (forged origin, replayed events).
- **Observability:** correlation and causation ids in traces, consumer lag and sync health metrics.
- **Testing:** unit tests per generator, golden IR and generated-file fixtures, EF model versus metadata equality, migration
  pending-change gate, Testcontainers PostgreSQL/Kafka/Redis integration, multi-pod origin-filter tests.

## 7. Proof of concept (before scaling to all 17 models)
Three models, three services: `BusinessUnit` (atomic, businessunit-api), `Warehouse` (atomic, warehouse-api),
`WarehouseProfile` (composite, warehouse-profile-api).
1. Add BusinessUnit YAML → `foundgine generate all` → entity, typed id, converter, EF configuration, `BusinessUnitDbContext`, design-time
   factory, semantics config.
2. `foundgine generate migrations` + `foundgine migrate` → `business_units` exists; `has-pending-model-changes` is clean.
3. Create a BusinessUnit → outbox → Kafka → WarehouseProfile consumer → inbox → projection → Redis refreshed.
4. Restart services mid-stream; run two pods; verify recovery and origin filtering.

## 8. Schedule (indicative, small team)
| Phase | Duration |
|---|---|
| 1 YAML platform spec | 1–2 wk |
| 2 IR + compiler | 2–3 wk |
| 3 Model, semantic and **EF Core scaffolding** generation | 3 wk |
| 4 Persistence runtime and **EF migrations** | 2–3 wk |
| 5 Outbox + publisher | 2 wk |
| 6 Consumers + inbox | 2–3 wk |
| 7 Composite engine | 3–4 wk |
| 8 Redis | 1–2 wk |
| 9 Auto-registration | 1–2 wk |
| 10 CLIs + Java generator | 3–4 wk |

About 18–26 weeks to a production-quality first platform. Phases 5–8 can overlap once the IR (Phase 2) and the EF scaffolding (Phase 3) are stable.

## 9. Priorities
| P | Deliverable | Proves |
|---|---|---|
| P0 | YAML platform spec + canonical IR | The declarative contract |
| P0 | C# semantic + **EF Core entity/DbContext/configuration** generator | Hand-written configuration and DDL can go |
| P1 | EF migrations + atomic runtime | Local ownership and persistence |
| P1 | Outbox + consumer/inbox | Reliable distributed sync |
| P2 | Composite engine + Redis | Cross-model composition, distributed state |
| P3 | Java generator + CLI parity | Language support |

First milestone: one YAML model, one command, generated BusinessUnit entity + EF configuration + `DbContext` + migration running against
PostgreSQL, with no hand-written `BusinessUnitConfiguration` and no hand DDL.

## 10. Definition of done
- [ ] Model created from semantic YAML (atomic or composite, with owning service)
- [ ] Local C#/Java entity and typed ids generated
- [ ] `Semantics.Configuration` generated
- [ ] EF Core `IEntityTypeConfiguration<T>`, typed-id converters and the service `DbContext` generated (JPA entities + `orm.xml` for Java)
- [ ] Design-time `DbContext` factory generated; `dotnet ef` works without the host
- [ ] EF model equals the Foundgine persistence metadata (generated test)
- [ ] Migrations generated by EF from the generated context; pending-change gate in CI; hand DDL retired
- [ ] Repository and identity map generated and registered
- [ ] Open intent API registration generated
- [ ] Transactional outbox and Kafka publisher generated
- [ ] Kafka consumers generated from subscriptions; inbox gives idempotent processing
- [ ] Own-pod events discarded, other-pod events applied
- [ ] Composite sync: snapshot + incremental + reconciliation
- [ ] Redis cache and pod runtime state generated
- [ ] Recovery after service or consumer restart
- [ ] Regeneration never overwrites hand-written code
- [ ] Identical IR and compatible contracts across Java and C#
