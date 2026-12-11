# Foundgine.Providers.Kafka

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
