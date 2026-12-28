# Foundgine.Providers.Kafka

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

Change data capture (CDC) sync over Kafka, using Debezium only. There is no outbox table and no Kafka client library in the
application: Kafka Connect does all the Kafka I/O and this package builds, registers and guards the connectors.

```
publisher service                              Kafka                         subscriber service
entity table ──WAL──> Debezium PostgreSQL ──> {prefix}.{schema}.{table} ──> Debezium JDBC sink ──> entity table
                      source connector        (native change events)         (upsert / delete)    + version guard trigger
```

## Publisher

```csharp
services.AddFoundgineCdcPublisher(o =>
{
    o.DatabaseHost = "db"; o.DatabaseName = "supply"; o.DatabaseUser = "cdc";
    o.DatabasePassword = "${file:/secrets/db.properties:password}";   // Connect config provider, not a literal
    o.TopicPrefix = "foundgine.supply";
    o.Mappings.Add(new FoundgineCdcEntityMapping(
        "Warehouse", "public", "warehouse", KeyColumn: "id", VersionColumn: "row_version",
        Columns: ["name", "city"], TenantColumn: "tenant_id"));
});
```

The source connector captures only the mapped columns (`column.include.list`). The source database needs `wal_level=logical`
and a role with `REPLICATION`.

## Subscriber

```csharp
services.AddFoundgineCdcSubscriber(o =>
{
    o.ConnectUrl = "http://connect:8083";
    o.SourceTopicPrefix = "foundgine.supply";
    o.JdbcUrl = "jdbc:postgresql://db/warehouse";
    o.JdbcPassword = "${file:/secrets/db.properties:syncpw}";
    o.GuardRole = "foundgine_sync";            // the database role the sink connects as
    o.Mappings.Add(warehouseMapping with { TargetTable = "warehouse_profile" });
});
```

At start-up the host installs the version guard on each target table, then registers one Debezium JDBC sink connector per
table (`PUT /connectors/{name}/config`, idempotent). The host's `NpgsqlDataSource` must be able to create functions and triggers.
Create the `foundgine_sync` role and its table privileges yourself.

## Guarantees and limits (read before relying on it)

- **Delivery is at least once.** After a task restart the sink replays recent events. The guard trigger makes the sink role skip
  any update whose version is not newer than the stored row, so replays and reordering cannot overwrite newer data. It does not
  affect any other role, so local writes are unaffected.
- **The version column must increase on every change** (for example the concurrency token). An update that keeps the same
  version is silently skipped when it arrives through the sink.
- **Deletes are not version-guarded**: a delete event carries only the key, so it is applied in order. Per-key ordering comes
  from Kafka partitioning by primary key.
- **No origin filtering.** CDC events do not say which service or pod wrote the row, so the plan's origin-instance filter does
  not apply. Prevent loops by topology: replicate in one direction per table.
- **Full-row state, not intent.** Subscribers receive row changes, not domain events. Cross-aggregate invariants are not carried.
- **Tenant isolation is a topic-level trust decision.** The tenant column is replicated as data; protect topics with Kafka ACLs.
- **Schema changes** to a mapped table need the target table changed first (`schema.evolution=none`).
- **Not the transactional outbox.** The existing `foundgine_outbox` and `FoundgineOutboxDispatcher` are unchanged and independent.

## Status

Written from the Debezium documentation without a Kafka Connect cluster or a .NET SDK. Unit tests cover the connector
configuration, validation and guard SQL; `CdcVersionGuardIntegrationTests` needs Docker. None of it has been run. Verify the
connector settings (notably the JDBC sink's `collection.name.format`, which Debezium has renamed across versions) against your
Debezium version before use. No Java port yet.
