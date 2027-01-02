package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Owner-side persistence: the entity change and its outbox event commit in one database transaction. Every write names its tenant;
 * rows are keyed by (tenant, business key), and there is no default tenant on this path.
 */
public final class OwnerStore {
    private final SyncPlan plan;
    private final Map<String, Object> service;
    private final Connection connection;
    private final String instance;

    public OwnerStore(SyncPlan plan, String serviceId, Connection connection, String instance) {
        this.plan = plan;
        this.service = plan.service(serviceId);
        this.connection = connection;
        this.instance = instance;
    }

    /** Appends one envelope to the service's outbox in the caller's transaction (the tenant column mirrors the envelope's). */
    public static void writeOutbox(Unit unit, SyncPlan plan, Map<String, Object> service, Map<String, Object> event) {
        var model = SyncPlan.map(event.get("model"));
        var aggregate = SyncPlan.map(event.get("aggregate"));
        var tenant = SyncPlan.str(event, "tenant");
        var a = new Sql.Args();
        var sql = "INSERT INTO " + Sql.q(SyncPlan.str(service, "schema"), SyncPlan.str(SyncPlan.map(service.get("outbox")), "table"))
                + " (id, " + Sql.q(plan.tenantColumn()) + ", aggregate_type, aggregate_id, event_key, event_type, topic, payload) VALUES ("
                + a.add(SyncPlan.str(event, "id"), "uuid") + ", " + a.add(tenant) + ", "
                + a.add(SyncPlan.str(model, "name") + "@" + SyncPlan.str(model, "version")) + ", "
                + a.add(SyncPlan.str(aggregate, "id")) + ", " + a.add(Tenancy.messageKey(tenant, SyncPlan.str(aggregate, "id"))) + ", "
                + a.add(SyncPlan.str(event, "type")) + ", " + a.add(SyncPlan.str(SyncPlan.map(service.get("events")), "topic")) + ", "
                + a.add(Json.canonical(event), "jsonb") + ")";
        unit.exec(sql, a);
    }

    private Map<String, Object> row(Map<String, Object> table, Map<String, Object> data) {
        var columns = SyncPlan.objects(table.get("columns"));
        var missing = new ArrayList<String>();
        for (var k : SyncPlan.strings(table.get("key"))) {
            var v = data.get(k);
            if (v == null || (v instanceof String s && s.isEmpty())) missing.add(k);
        }
        if (!missing.isEmpty()) throw new IllegalArgumentException(table.get("model") + ": key " + missing + " is required");
        Set<String> known = columns.stream().map(c -> SyncPlan.str(c, "property")).collect(Collectors.toSet());
        var unknown = data.keySet().stream().filter(k -> !known.contains(k)).sorted().toList();
        if (!unknown.isEmpty()) throw new IllegalArgumentException(table.get("model") + ": unknown properties " + unknown);
        var row = new LinkedHashMap<String, Object>();
        for (var c : columns) row.put(SyncPlan.str(c, "property"), Values.normalize(c, data.get(SyncPlan.str(c, "property"))));
        return row;
    }

    private Map<String, Object> keyColumn(Map<String, Object> table, String property) {
        for (var c : SyncPlan.objects(table.get("columns"))) if (property.equals(c.get("property"))) return c;
        throw new PlanException("model " + table.get("model") + " has no property '" + property + "'");
    }

    /** WHERE clause of one row: the tenant first, then the business key. Placeholders are added in text order. */
    private String keyFilter(Map<String, Object> table, Sql.Args args, String tenant, List<Object> keyValues) {
        var parts = new ArrayList<String>();
        parts.add(Sql.q(plan.tenantColumn()) + " = " + args.add(tenant));
        var keys = SyncPlan.strings(table.get("key"));
        for (int i = 0; i < keys.size(); i++) {
            var column = keyColumn(table, keys.get(i));
            parts.add(Sql.q(SyncPlan.str(column, "column")) + " = " + Values.bind(args, column, keyValues.get(i)));
        }
        return String.join(" AND ", parts);
    }

    private record Current(Map<String, Object> row, long version) {}

    private Current select(Unit unit, Map<String, Object> table, String tenant, List<Object> keyValues) {
        var args = new Sql.Args();
        var columns = SyncPlan.objects(table.get("columns"));
        var select = columns.stream().map(Values::readExpression).collect(Collectors.joining(", "));
        var sql = "SELECT " + select + ", row_version FROM " + Sql.q(SyncPlan.str(table, "schema"), SyncPlan.str(table, "table"))
                + " WHERE " + keyFilter(table, args, tenant, keyValues) + " FOR UPDATE";
        var record = unit.one(sql, args);
        if (record == null) return null;
        var row = new LinkedHashMap<String, Object>();
        for (int i = 0; i < columns.size(); i++) row.put(SyncPlan.str(columns.get(i), "property"), Values.fromDb(columns.get(i), record[i]));
        return new Current(row, ((Number) record[record.length - 1]).longValue());
    }

    /** Quoted tombstone table, or null when the service takes part in no mutation. */
    private String versions() {
        var ledger = SyncPlan.map(service.get("mutationLedger"));
        return ledger == null ? null : Sql.q(SyncPlan.str(service, "schema"), SyncPlan.str(ledger, "versions"));
    }

    /** Version of a new row: above the last delete of the same key, so projections do not drop it as stale. */
    private long nextVersion(Unit unit, Map<String, Object> table, String tenant, Map<String, Object> row) {
        if (versions() == null) return 1;
        var a = new Sql.Args();
        var last = unit.one("SELECT row_version FROM " + versions() + " WHERE " + Sql.q(plan.tenantColumn()) + " = " + a.add(tenant)
                + " AND model = " + a.add(SyncPlan.str(table, "model")) + " AND aggregate_id = " + a.add(Values.aggregateId(table, row))
                + " FOR UPDATE", a);
        return last == null ? 1 : ((Number) last[0]).longValue() + 1;
    }

    private void tombstone(Unit unit, Map<String, Object> table, String tenant, Map<String, Object> row, long version) {
        if (versions() == null) return;
        var a = new Sql.Args();
        unit.exec("INSERT INTO " + versions() + " (" + Sql.q(plan.tenantColumn()) + ", model, aggregate_id, row_version) VALUES ("
                + a.add(tenant) + ", " + a.add(SyncPlan.str(table, "model")) + ", " + a.add(Values.aggregateId(table, row)) + ", "
                + a.add(version) + ") ON CONFLICT (" + Sql.q(plan.tenantColumn()) + ", model, aggregate_id) DO UPDATE SET row_version = EXCLUDED.row_version", a);
    }

    private void insertRow(Unit unit, Map<String, Object> table, String tenant, Map<String, Object> row, long version) {
        var a = new Sql.Args();
        var names = new ArrayList<String>();
        var placeholders = new ArrayList<String>();
        names.add(Sql.q(plan.tenantColumn()));
        placeholders.add(a.add(tenant));
        for (var c : SyncPlan.objects(table.get("columns"))) {
            names.add(Sql.q(SyncPlan.str(c, "column")));
            placeholders.add(Values.bind(a, c, row.get(SyncPlan.str(c, "property"))));
        }
        names.add("row_version");
        placeholders.add(a.add(version));
        unit.exec("INSERT INTO " + Sql.q(SyncPlan.str(table, "schema"), SyncPlan.str(table, "table")) + " (" + String.join(", ", names)
                + ") VALUES (" + String.join(", ", placeholders) + ")", a);
    }

    /** Create-only write inside the caller's transaction; null when the key exists. Returns the outbox event. */
    Map<String, Object> insert(Unit unit, Map<String, Object> table, Map<String, Object> data, String correlationId, String tenant) {
        var row = row(table, data);
        if (select(unit, table, tenant, SyncPlan.strings(table.get("key")).stream().map(row::get).toList()) != null) return null;
        var version = nextVersion(unit, table, tenant, row);
        insertRow(unit, table, tenant, row, version);
        var event = Envelope.build(SyncPlan.str(table, "model"), "upserted", service, instance, Values.aggregateId(table, row), version,
                Values.toJson(table, row), correlationId, null, tenant);
        writeOutbox(unit, plan, service, event);
        return event;
    }

    /**
     * Deletes a row inside the caller's transaction, only while it is still at {@code expectedVersion} (-1: any).
     * False when the row is already gone.
     */
    boolean remove(Unit unit, Map<String, Object> table, Map<String, Object> key, long expectedVersion, String correlationId, String tenant) {
        List<Object> keyValues = new ArrayList<>();
        for (var k : SyncPlan.strings(table.get("key"))) keyValues.add(Values.normalize(keyColumn(table, k), key.get(k)));
        var current = select(unit, table, tenant, keyValues);
        if (current == null) return false;
        if (expectedVersion >= 0 && current.version() != expectedVersion)
            throw new MutationStore.Conflict(table.get("model") + " was changed after this mutation wrote it; it is not deleted");
        var a = new Sql.Args();
        unit.exec("DELETE FROM " + Sql.q(SyncPlan.str(table, "schema"), SyncPlan.str(table, "table")) + " WHERE "
                + keyFilter(table, a, tenant, keyValues), a);
        tombstone(unit, table, tenant, current.row(), current.version() + 1);
        // The delete event carries the last state (join values) and a version above the last write.
        writeOutbox(unit, plan, service, Envelope.build(SyncPlan.str(table, "model"), "deleted", service, instance,
                Values.aggregateId(table, current.row()), current.version() + 1, Values.toJson(table, current.row()), correlationId, null, tenant));
        return true;
    }

    /** Insert or update one row of {@code tenant} and append its {@code upserted} event; null when nothing changed. */
    public Map<String, Object> upsert(String model, Map<String, Object> data, String correlationId, String tenant) {
        tenant = Tenancy.check(tenant);
        var table = plan.table(plan.modelId(service, model));
        var row = row(table, data);
        var keys = SyncPlan.strings(table.get("key"));
        List<Object> keyValues = keys.stream().map(row::get).toList();
        var columns = SyncPlan.objects(table.get("columns"));
        try (var unit = new Unit(connection)) {
            var current = select(unit, table, tenant, keyValues);
            var target = Sql.q(SyncPlan.str(table, "schema"), SyncPlan.str(table, "table"));
            long version;
            if (current == null) {
                version = nextVersion(unit, table, tenant, row);
                insertRow(unit, table, tenant, row, version);
            } else {
                if (Values.same(current.row(), row)) return null;
                var a = new Sql.Args();
                var assignments = new ArrayList<String>();
                for (var c : columns) {
                    var property = SyncPlan.str(c, "property");
                    if (!keys.contains(property)) assignments.add(Sql.q(SyncPlan.str(c, "column")) + " = " + Values.bind(a, c, row.get(property)));
                }
                var sql = "UPDATE " + target + " SET " + String.join(", ", assignments)
                        + ", row_version = row_version + 1, updated_at = now() WHERE " + keyFilter(table, a, tenant, keyValues)
                        + " RETURNING row_version";
                version = ((Number) unit.one(sql, a)[0]).longValue();
            }
            var event = Envelope.build(SyncPlan.str(table, "model"), "upserted", service, instance, Values.aggregateId(table, row), version,
                    Values.toJson(table, row), correlationId, null, tenant);
            writeOutbox(unit, plan, service, event);
            unit.commit();
            return event;
        }
    }

    public Map<String, Object> upsert(String model, Map<String, Object> data, String tenant) { return upsert(model, data, null, tenant); }

    public Map<String, Object> delete(String model, Map<String, Object> key, String correlationId, String tenant) {
        tenant = Tenancy.check(tenant);
        var table = plan.table(plan.modelId(service, model));
        List<Object> keyValues = new ArrayList<>();
        for (var k : SyncPlan.strings(table.get("key"))) keyValues.add(Values.normalize(keyColumn(table, k), key.get(k)));
        try (var unit = new Unit(connection)) {
            var current = select(unit, table, tenant, keyValues);
            if (current == null) return null;
            var a = new Sql.Args();
            unit.exec("DELETE FROM " + Sql.q(SyncPlan.str(table, "schema"), SyncPlan.str(table, "table")) + " WHERE "
                    + keyFilter(table, a, tenant, keyValues), a);
            tombstone(unit, table, tenant, current.row(), current.version() + 1);
            // The delete event carries the last state (join values) and a version above the last write.
            var event = Envelope.build(SyncPlan.str(table, "model"), "deleted", service, instance, Values.aggregateId(table, current.row()),
                    current.version() + 1, Values.toJson(table, current.row()), correlationId, null, tenant);
            writeOutbox(unit, plan, service, event);
            unit.commit();
            return event;
        }
    }

    /**
     * Initial load / reconciliation: one {@code snapshot} event per current row, at the row's current version. Every tenant's rows
     * are snapshotted (each event carries its own tenant) unless {@code tenant} narrows it to one.
     */
    public int snapshot(String model, String correlationId, String tenant) {
        return snapshot(model, correlationId, tenant, null, null);
    }

    /** One row of an owner as it is now. */
    public record OwnerRow(String aggregateId, long version, Map<String, Object> data) {}

    /** The rows of one subject as they are now. Writes nothing. */
    public List<OwnerRow> current(String model, String tenant, String property, String value) {
        var table = plan.table(plan.modelId(service, model));
        var result = new ArrayList<OwnerRow>();
        try (var unit = new Unit(connection)) {
            forEachRow(unit, table, Tenancy.check(tenant), property, value,
                    (owner, id, version, data) -> result.add(new OwnerRow(id, version, data)));
            unit.commit();
        }
        return result;
    }

    private interface RowSink { void accept(String tenant, String aggregateId, long version, Map<String, Object> data); }

    private void forEachRow(Unit unit, Map<String, Object> table, String tenant, String property, String value, RowSink sink) {
        var columns = SyncPlan.objects(table.get("columns"));
        var a = new Sql.Args();
        var order = new ArrayList<String>();
        order.add(Sql.q(plan.tenantColumn()));
        SyncPlan.strings(table.get("keyColumns")).forEach(k -> order.add(Sql.q(k)));
        var sql = "SELECT " + Sql.q(plan.tenantColumn()) + ", " + columns.stream().map(Values::readExpression).collect(Collectors.joining(", "))
                + ", row_version FROM " + Sql.q(SyncPlan.str(table, "schema"), SyncPlan.str(table, "table"));
        var filters = new ArrayList<String>();
        if (tenant != null) filters.add(Sql.q(plan.tenantColumn()) + " = " + a.add(tenant));
        if (property != null) {
            var column = columns.stream().filter(c -> SyncPlan.str(c, "property").equals(property)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(SyncPlan.str(table, "model") + " has no property '" + property + "'"));
            filters.add(Sql.q(SyncPlan.str(column, "column")) + " = " + Values.bind(a, column, value));
        }
        if (!filters.isEmpty()) sql += " WHERE " + String.join(" AND ", filters);
        for (var record : unit.query(sql + " ORDER BY " + String.join(", ", order), a)) {
            var row = new LinkedHashMap<String, Object>();
            for (int i = 0; i < columns.size(); i++) row.put(SyncPlan.str(columns.get(i), "property"), Values.fromDb(columns.get(i), record[i + 1]));
            sink.accept((String) record[0], Values.aggregateId(table, row), ((Number) record[record.length - 1]).longValue(), Values.toJson(table, row));
        }
    }

    /** With {@code property}, only the rows of one subject: that needs a model and a tenant, since a key is unique inside a tenant. */
    public int snapshot(String model, String correlationId, String tenant, String property, String value) {
        if (property != null && (model == null || tenant == null))
            throw new IllegalArgumentException("a snapshot of one subject needs a model and a tenant");
        if (tenant != null) tenant = Tenancy.check(tenant);
        var tables = model != null ? List.of(plan.table(plan.modelId(service, model))) : SyncPlan.objects(service.get("tables"));
        var count = new int[1];
        try (var unit = new Unit(connection)) {
            for (var table : tables)
                forEachRow(unit, table, tenant, property, value, (owner, id, version, data) -> {
                    writeOutbox(unit, plan, service, Envelope.build(SyncPlan.str(table, "model"), "snapshot", service, instance,
                            id, version, data, correlationId, null, owner));
                    count[0]++;
                });
            unit.commit();
        }
        return count[0];
    }
}
