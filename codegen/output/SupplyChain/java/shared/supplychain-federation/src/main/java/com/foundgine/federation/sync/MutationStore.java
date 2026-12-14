package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Owner side of a saga step. The step record, the row and its outbox event commit in one transaction, so a retried apply or
 * compensate has no second effect, and a compensation that arrives first bars the late apply.
 */
public final class MutationStore {
    /** The step cannot be done: the row exists, was changed since, is referenced, or the step was compensated. */
    public static final class Conflict extends RuntimeException {
        Conflict(String message) { super(message); }
    }

    public record Applied(String eventId, long version) {}

    private final SyncPlan plan;
    private final Map<String, Object> service;
    private final Connection connection;
    private final String instance;
    private final String steps;

    public MutationStore(SyncPlan plan, String serviceId, Connection connection, String instance) {
        this.plan = plan;
        this.service = plan.service(serviceId);
        this.connection = connection;
        this.instance = instance;
        var ledger = SyncPlan.map(service.get("mutationLedger"));
        if (ledger == null) throw new PlanException("service '" + serviceId + "' takes part in no declared mutation");
        this.steps = Sql.q(SyncPlan.str(service, "schema"), SyncPlan.str(ledger, "steps"));
    }

    private static final class Record {
        String status, model, hash, key, eventId;
        long version;
    }

    /** Inserts the step row, or returns the existing one locked. A concurrent duplicate waits on the primary key here. */
    private Record claim(Unit unit, String tenant, String mutationId, String stepId, String status) {
        var a = new Sql.Args();
        var inserted = unit.exec("INSERT INTO " + steps + " (" + Sql.q(plan.tenantColumn()) + ", mutation_id, step_id, status) VALUES ("
                + a.add(tenant) + ", " + a.add(mutationId) + ", " + a.add(stepId) + ", " + a.add(status) + ") ON CONFLICT DO NOTHING", a);
        if (inserted == 1) return null;
        var s = new Sql.Args();
        var row = unit.one("SELECT status, model, request_hash, CAST(row_key AS text), row_version, event_id FROM " + steps + " WHERE "
                + Sql.q(plan.tenantColumn()) + " = " + s.add(tenant) + " AND mutation_id = " + s.add(mutationId)
                + " AND step_id = " + s.add(stepId) + " FOR UPDATE", s);
        var record = new Record();
        record.status = (String) row[0];
        record.model = (String) row[1];
        record.hash = row[2] == null ? null : String.valueOf(row[2]).strip();
        record.key = (String) row[3];
        record.version = row[4] == null ? 0 : ((Number) row[4]).longValue();
        record.eventId = (String) row[5];
        return record;
    }

    private static void check(String id) {
        if (id == null || id.isBlank() || id.length() > 128) throw new IllegalArgumentException("mutationId and stepId must be 1-128 characters");
    }

    public Applied apply(String mutationId, String stepId, String model, Map<String, Object> data, String tenant) {
        check(mutationId);
        check(stepId);
        tenant = Tenancy.check(tenant);
        var modelId = plan.modelId(service, model);
        var table = plan.table(modelId);
        var hash = sha256(modelId + Json.canonical(data));
        try (var unit = new Unit(connection)) {
            var existing = claim(unit, tenant, mutationId, stepId, "applying");
            if (existing != null) {
                if (existing.status.equals("compensated")) throw new Conflict("step " + stepId + " was already compensated");
                if (!hash.equals(existing.hash)) throw new Conflict("step " + stepId + " was applied with other data");
                return new Applied(existing.eventId, existing.version);
            }
            var written = new OwnerStore(plan, SyncPlan.str(service, "id"), connection, instance).insert(unit, table, data, mutationId, tenant);
            if (written == null) throw new Conflict(modelId + " already exists");
            var key = new LinkedHashMap<String, Object>();
            var row = SyncPlan.map(written.get("data"));
            for (var k : SyncPlan.strings(table.get("key"))) key.put(k, row.get(k));
            var version = ((Number) SyncPlan.map(written.get("aggregate")).get("version")).longValue();
            var a = new Sql.Args();
            unit.exec("UPDATE " + steps + " SET status = 'applied', model = " + a.add(modelId) + ", request_hash = " + a.add(hash)
                    + ", row_key = " + a.add(Json.canonical(key), "jsonb") + ", row_version = " + a.add(version)
                    + ", event_id = " + a.add(SyncPlan.str(written, "id")) + ", updated_at = now() WHERE " + Sql.q(plan.tenantColumn())
                    + " = " + a.add(tenant) + " AND mutation_id = " + a.add(mutationId) + " AND step_id = " + a.add(stepId), a);
            unit.commit();
            return new Applied(SyncPlan.str(written, "id"), version);
        } catch (IllegalStateException e) {
            throw asConflict(e);
        }
    }

    /** True when a row was removed; false when there was nothing to remove (the step is then barred). */
    public boolean compensate(String mutationId, String stepId, String tenant) {
        check(mutationId);
        check(stepId);
        tenant = Tenancy.check(tenant);
        try (var unit = new Unit(connection)) {
            var existing = claim(unit, tenant, mutationId, stepId, "compensated");
            if (existing == null) {
                unit.commit();
                return false;
            }
            if (existing.status.equals("compensated")) return existing.eventId != null; // replay keeps the first answer
            var store = new OwnerStore(plan, SyncPlan.str(service, "id"), connection, instance);
            var removed = store.remove(unit, plan.table(existing.model), SyncPlan.map(Json.parse(existing.key)), existing.version, mutationId, tenant);
            var a = new Sql.Args();
            unit.exec("UPDATE " + steps + " SET status = 'compensated', updated_at = now() WHERE " + Sql.q(plan.tenantColumn()) + " = "
                    + a.add(tenant) + " AND mutation_id = " + a.add(mutationId) + " AND step_id = " + a.add(stepId), a);
            unit.commit();
            return removed;
        } catch (IllegalStateException e) {
            throw asConflict(e);
        }
    }

    /** Constraint and value errors (SQLSTATE classes 23 and 22) cannot succeed on retry. */
    private static RuntimeException asConflict(IllegalStateException e) {
        if (e.getCause() instanceof SQLException sql && sql.getSQLState() != null
                && (sql.getSQLState().startsWith("23") || sql.getSQLState().startsWith("22")))
            return new Conflict("the database refused the step (SQLSTATE " + sql.getSQLState() + ")");
        return e;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
