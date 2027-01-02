package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Composite projection consumer (the composition service): transport events + inbox -> locally persisted composite rows. Per message, in
 * ONE database transaction: inbox insert (idempotency) -> origin/ownership checks -> versioned source-state upsert -> recomputation
 * of the affected composites -> the composite's own outbox event. The offset is committed only after that transaction commits.
 * Every event belongs to exactly one tenant; nothing is joined, counted or deleted across tenants.
 */
public final class ProjectionConsumer {
    private final SyncPlan plan;
    private final Map<String, Object> service;
    private final Connection connection;
    private final Transport transport;
    private final String instance;
    private final Map<String, Object> composition;
    private final Map<String, Object> target;
    private final String inbox, sources, pending, targetTable, tenantColumn;
    private final Map<String, Map<String, Object>> subscriptions = new LinkedHashMap<>();
    private final Map<String, String> topicOwner = new LinkedHashMap<>();
    private final Map<String, String> joinProperty = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> columns = new LinkedHashMap<>();
    private final String key;
    private final boolean deletionPropagation;
    private final long timeoutMs;
    private final int maxAttempts;
    private final String group;
    private final List<String> topics;
    private final Map<String, Integer> stats = new LinkedHashMap<>();

    public ProjectionConsumer(SyncPlan plan, String serviceId, Connection connection, Transport transport, String instance) {
        this.plan = plan;
        this.connection = connection;
        this.transport = transport;
        this.instance = instance;
        this.service = plan.service(serviceId);
        this.composition = SyncPlan.map(service.get("composition"));
        if (composition == null || SyncPlan.map(service.get("inbox")) == null)
            throw new IllegalArgumentException("service '" + serviceId + "' declares no composition with an inbox");
        var schema = SyncPlan.str(service, "schema");
        this.target = plan.table(SyncPlan.str(composition, "model"));
        this.inbox = Sql.q(schema, SyncPlan.str(SyncPlan.map(service.get("inbox")), "table"));
        this.sources = Sql.q(schema, SyncPlan.str(composition, "sourcesTable"));
        this.pending = Sql.q(schema, SyncPlan.str(composition, "pendingTable"));
        this.targetTable = Sql.q(schema, SyncPlan.str(target, "table"));
        this.tenantColumn = Sql.q(plan.tenantColumn());
        var subs = SyncPlan.objects(service.get("subscriptions"));
        for (var s : subs) {
            subscriptions.put(SyncPlan.str(s, "model"), s);
            topicOwner.put(SyncPlan.str(s, "topic"), SyncPlan.str(s, "from"));
        }
        this.topics = subs.stream().map(s -> SyncPlan.str(s, "topic")).distinct().sorted().toList();
        this.group = SyncPlan.str(subs.get(0), "consumerGroup");
        for (var p : SyncPlan.objects(composition.get("parts"))) joinProperty.put(SyncPlan.str(p, "model"), SyncPlan.str(p, "joinProperty"));
        for (var a : SyncPlan.objects(composition.get("aggregates"))) joinProperty.put(SyncPlan.str(a, "count"), SyncPlan.str(a, "joinProperty"));
        this.maxAttempts = plan.maxAttempts();
        for (var c : SyncPlan.objects(target.get("columns"))) columns.put(SyncPlan.str(c, "property"), c);
        this.key = SyncPlan.str(composition, "key");
        this.deletionPropagation = SyncPlan.bool(composition, "deletionPropagation");
        this.timeoutMs = ((Number) SyncPlan.map(composition.get("completeness")).get("timeoutMs")).longValue();
    }

    public String group() { return group; }

    public List<String> topics() { return topics; }

    public Map<String, Integer> stats() { return stats; }

    // ---------------------------------------------------------------------------------------------------------- consume

    /** Processes messages until {@code idlePolls} consecutive empty polls (or maxMessages); returns the messages handled. */
    public int run(Transport.TransportConsumer consumer, Integer maxMessages, int idlePolls, Duration pollTimeout) {
        boolean own = consumer == null;
        if (own) consumer = transport.consumer(group, topics);
        int handled = 0, idle = 0;
        try {
            while (maxMessages == null || handled < maxMessages) {
                var message = consumer.poll(pollTimeout);
                if (message == null) {
                    if (++idle >= idlePolls) break;
                    continue;
                }
                idle = 0;
                handle(message);
                consumer.commit(message); // only after the database transaction committed
                handled++;
            }
        } finally {
            if (own) consumer.close();
        }
        return handled;
    }

    public String handle(Message message) {
        ParsedEvent event;
        try {
            event = Envelope.parse(message.value());
        } catch (InvalidEventException error) {
            return deadLetter(message, error.getMessage(), null);
        }
        Exception last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                var outcome = apply(message, event);
                stats.merge(outcome, 1, Integer::sum);
                return outcome;
            } catch (Exception error) {
                last = error; // transient or persistent: retried, then dead-lettered
            }
        }
        return deadLetter(message, String.valueOf(last), event);
    }

    private String deadLetter(Message message, String reason, ParsedEvent event) {
        var headers = new LinkedHashMap<String, Object>();
        headers.put("reason", reason);
        headers.put("topic", message.topic());
        headers.put("partition", (long) message.partition());
        headers.put("offset", message.offset());
        var body = new LinkedHashMap<String, Object>();
        body.put("deadLetter", headers);
        body.put("value", new String(message.value(), StandardCharsets.UTF_8));
        transport.publish(plan.deadLetterTopic(message.topic()), message.key(), Json.canonical(body).getBytes(StandardCharsets.UTF_8));
        transport.flush();
        if (event != null) {
            try (var unit = new Unit(connection)) {
                inbox(unit, event, message, "dead-lettered");
                unit.commit();
            }
        }
        stats.merge("dead-lettered", 1, Integer::sum);
        return "dead-lettered";
    }

    private boolean inbox(Unit unit, ParsedEvent e, Message message, String outcome) {
        var a = new Sql.Args();
        var sql = "INSERT INTO " + inbox + " (event_id, " + tenantColumn + ", model, aggregate_id, aggregate_version, origin_service, origin_instance, topic, "
                + "kafka_partition, kafka_offset, outcome) VALUES (" + a.add(e.id().toString(), "uuid") + ", " + a.add(e.tenant()) + ", " + a.add(e.model()) + ", "
                + a.add(e.aggregateId()) + ", " + a.add(e.version()) + ", " + a.add(e.originService()) + ", " + a.add(e.originInstance()) + ", "
                + a.add(message.topic()) + ", " + a.add((long) message.partition()) + ", " + a.add(message.offset()) + ", " + a.add(outcome)
                + ") ON CONFLICT (event_id) DO NOTHING";
        return unit.exec(sql, a) == 1;
    }

    private String apply(Message message, ParsedEvent e) {
        try (var unit = new Unit(connection)) {
            String outcome;
            var sub = subscriptions.get(e.model());
            if (e.originService().equals(SyncPlan.str(service, "id"))) outcome = "own-origin";
            else if (!e.originService().equals(topicOwner.get(message.topic())) || (sub != null && !SyncPlan.str(sub, "from").equals(e.originService())))
                outcome = "rejected"; // forged origin: not the topic's owner or not the model's owner
            else if (sub == null) outcome = "ignored"; // published by the owner, but not subscribed
            else outcome = null;
            if (!inbox(unit, e, message, outcome != null ? outcome : "applied")) return "duplicate"; // close rolls back; nothing was written
            if (outcome != null) {
                unit.commit();
                return outcome;
            }
            outcome = applySource(unit, e);
            if (!outcome.equals("applied")) {
                var a = new Sql.Args();
                unit.exec("UPDATE " + inbox + " SET outcome = " + a.add(outcome) + " WHERE event_id = " + a.add(e.id().toString(), "uuid"), a);
            }
            unit.commit();
            return outcome;
        }
    }

    // ------------------------------------------------------------------------------------------------------ source state

    private String applySource(Unit unit, ParsedEvent e) {
        var a = new Sql.Args();
        var current = unit.one("SELECT aggregate_version, join_value FROM " + sources + " WHERE " + tenantColumn + " = " + a.add(e.tenant())
                + " AND model = " + a.add(e.model()) + " AND aggregate_id = " + a.add(e.aggregateId()) + " FOR UPDATE", a);
        if (current != null) {
            long stored = ((Number) current[0]).longValue();
            if (e.version() <= stored) return e.kind().equals("snapshot") && e.version() == stored ? "unchanged" : "stale";
        }
        var joinNode = e.data().get(joinProperty.get(e.model()));
        String join = joinNode == null ? null : String.valueOf(Values.fromJson(joinNode));
        var b = new Sql.Args();
        unit.exec("INSERT INTO " + sources + " (" + tenantColumn + ", model, aggregate_id, aggregate_version, join_value, data, deleted) VALUES ("
                + b.add(e.tenant()) + ", " + b.add(e.model()) + ", " + b.add(e.aggregateId()) + ", " + b.add(e.version()) + ", " + b.add(join) + ", "
                + b.add(Json.canonical(e.data()), "jsonb") + ", " + b.add(e.kind().equals("deleted")) + ") ON CONFLICT (" + tenantColumn
                + ", model, aggregate_id) DO UPDATE SET aggregate_version = EXCLUDED.aggregate_version, join_value = EXCLUDED.join_value, "
                + "data = EXCLUDED.data, deleted = EXCLUDED.deleted, updated_at = now()", b);
        Set<String> affected = new java.util.LinkedHashSet<>();
        if (join != null) affected.add(join);
        if (current != null && current[1] instanceof String previous) affected.add(previous);
        for (var value : affected) recompute(unit, e.tenant(), value, e, false);
        return "applied";
    }

    // -------------------------------------------------------------------------------------------------------- composite

    private record Source(Map<String, Object> data, boolean deleted) {}

    private List<Source> sources(Unit unit, String tenant, String model, String join, boolean includeDeleted) {
        var a = new Sql.Args();
        var sql = "SELECT CAST(data AS text), deleted FROM " + sources + " WHERE " + tenantColumn + " = " + a.add(tenant) + " AND model = " + a.add(model)
                + " AND join_value = " + a.add(join) + (includeDeleted ? "" : " AND NOT deleted") + " ORDER BY aggregate_id";
        var result = new ArrayList<Source>();
        for (var r : unit.query(sql, a)) result.add(new Source(SyncPlan.map(Json.parse((String) r[0])), (Boolean) r[1]));
        return result;
    }

    private record Computed(Map<String, Object> values, List<String> missing, boolean anyPart) {}

    private Computed computeValues(Unit unit, String tenant, String join) {
        return compose(join, model -> sources(unit, tenant, model, join, false));
    }

    /** The value rules, over rows from anywhere: the stored copy, or what the owners hold now. */
    private Computed compose(String join, java.util.function.Function<String, List<Source>> rowsOf) {
        var parts = new LinkedHashMap<String, Map<String, Object>>();
        var missing = new ArrayList<String>();
        boolean anyPart = false;
        for (var part : SyncPlan.objects(composition.get("parts"))) {
            var rows = rowsOf.apply(SyncPlan.str(part, "model"));
            parts.put(SyncPlan.str(part, "model"), rows.isEmpty() ? null : rows.get(0).data());
            anyPart |= !rows.isEmpty();
            if (SyncPlan.bool(part, "required") && rows.isEmpty()) missing.add(SyncPlan.str(part, "model"));
        }
        var values = new LinkedHashMap<String, Object>();
        values.put(key, join);
        for (var copy : SyncPlan.objects(composition.get("copies"))) {
            var source = parts.get(SyncPlan.str(copy, "from"));
            values.put(SyncPlan.str(copy, "property"), source == null ? null : Values.fromJson(source.get(SyncPlan.str(copy, "property"))));
        }
        for (var aggregate : SyncPlan.objects(composition.get("aggregates"))) {
            var where = SyncPlan.map(aggregate.get("where"));
            Set<String> allowed = where == null ? null : new HashSet<>(SyncPlan.strings(where.get("in")));
            long count = 0;
            for (var source : rowsOf.apply(SyncPlan.str(aggregate, "count"))) {
                if (where == null) { count++; continue; }
                var value = Values.fromJson(source.data().get(SyncPlan.str(where, "property")));
                if (value != null && allowed.contains(String.valueOf(value))) count++;
            }
            // Zero rows from a domain that does not know the subject is unknown, not zero.
            var knownBy = (String) aggregate.get("knownBy");
            values.put(SyncPlan.str(aggregate, "property"), count == 0 && knownBy != null && parts.get(knownBy) == null ? null : (Long) count);
        }
        return new Computed(values, missing, anyPart);
    }

    private record Existing(Map<String, Object> values, long version, String status) {}

    private Existing current(Unit unit, String tenant, String join) {
        var props = new ArrayList<>(columns.keySet());
        var a = new Sql.Args();
        var keyColumn = columns.get(key);
        var select = props.stream().map(p -> Values.readExpression(columns.get(p))).collect(Collectors.joining(", "));
        var row = unit.one("SELECT " + select + ", row_version, sync_status FROM " + targetTable + " WHERE " + tenantColumn + " = " + a.add(tenant)
                + " AND " + Sql.q(SyncPlan.str(keyColumn, "column")) + " = " + Values.bind(a, keyColumn, join) + " FOR UPDATE", a);
        if (row == null) return null;
        var values = new LinkedHashMap<String, Object>();
        for (int i = 0; i < props.size(); i++) values.put(props.get(i), Values.fromDb(columns.get(props.get(i)), row[i]));
        return new Existing(values, ((Number) row[row.length - 2]).longValue(), (String) row[row.length - 1]);
    }

    private void clearPending(Unit unit, String tenant, String join) {
        var a = new Sql.Args();
        unit.exec("DELETE FROM " + pending + " WHERE " + tenantColumn + " = " + a.add(tenant) + " AND join_value = " + a.add(join), a);
    }

    /** Recomputes the composite of (tenant, join) from that tenant's source state only. */
    public String recompute(Unit unit, String tenant, String join, ParsedEvent cause, boolean forceIncomplete) {
        var computed = computeValues(unit, tenant, join);
        var values = computed.values();
        var current = current(unit, tenant, join);
        var keyColumn = columns.get(key);
        if (!computed.missing().isEmpty() && !forceIncomplete) {
            var tombstoned = computed.missing().stream().filter(m -> !sources(unit, tenant, m, join, true).isEmpty()).toList();
            if (current == null) {
                // any aggregate (OpenTickets) with a non-zero count also starts a wait, as in the Python consumer
                boolean hasAggregate = SyncPlan.objects(composition.get("aggregates")).stream()
                        .anyMatch(ag -> values.get(SyncPlan.str(ag, "property")) instanceof Long n && n > 0);
                if ((computed.anyPart() || hasAggregate) && !(deletionPropagation && !tombstoned.isEmpty())) {
                    var p = new Sql.Args();
                    unit.exec("INSERT INTO " + pending + " (" + tenantColumn + ", join_value) VALUES (" + p.add(tenant) + ", " + p.add(join) + ") ON CONFLICT DO NOTHING", p);
                    return "pending";
                }
                clearPending(unit, tenant, join);
                return "absent";
            }
            if (deletionPropagation && !tombstoned.isEmpty()) {
                var d = new Sql.Args();
                unit.exec("DELETE FROM " + targetTable + " WHERE " + tenantColumn + " = " + d.add(tenant) + " AND "
                        + Sql.q(SyncPlan.str(keyColumn, "column")) + " = " + Values.bind(d, keyColumn, join), d);
                emit(unit, tenant, "deleted", current.values(), current.version() + 1, cause);
                return "deleted";
            }
        }
        var status = computed.missing().isEmpty() ? "complete" : "incomplete";
        var props = new ArrayList<>(columns.keySet());
        var normalized = new LinkedHashMap<String, Object>();
        for (var p : props) normalized.put(p, Values.normalize(columns.get(p), values.get(p)));
        long version;
        if (current == null) {
            var a = new Sql.Args();
            var names = new ArrayList<String>();
            var placeholders = new ArrayList<String>();
            names.add(tenantColumn);
            placeholders.add(a.add(tenant));
            for (var p : props) {
                names.add(Sql.q(SyncPlan.str(columns.get(p), "column")));
                placeholders.add(Values.bind(a, columns.get(p), normalized.get(p)));
            }
            unit.exec("INSERT INTO " + targetTable + " (" + String.join(", ", names) + ", sync_status) VALUES (" + String.join(", ", placeholders) + ", " + a.add(status) + ")", a);
            version = 1;
        } else {
            if (Values.same(current.values(), normalized) && current.status().equals(status)) {
                clearPending(unit, tenant, join);
                return "unchanged";
            }
            var a = new Sql.Args();
            var sets = new ArrayList<String>();
            for (var p : props) if (!p.equals(key)) sets.add(Sql.q(SyncPlan.str(columns.get(p), "column")) + " = " + Values.bind(a, columns.get(p), normalized.get(p)));
            var sql = "UPDATE " + targetTable + " SET " + String.join(", ", sets) + ", sync_status = " + a.add(status)
                    + ", row_version = row_version + 1, updated_at = now() WHERE " + tenantColumn + " = " + a.add(tenant) + " AND "
                    + Sql.q(SyncPlan.str(keyColumn, "column")) + " = " + Values.bind(a, keyColumn, join) + " RETURNING row_version";
            version = ((Number) unit.one(sql, a)[0]).longValue();
        }
        if (status.equals("complete")) clearPending(unit, tenant, join);
        emit(unit, tenant, "upserted", normalized, version, cause);
        return status;
    }

    private void emit(Unit unit, String tenant, String kind, Map<String, Object> values, long version, ParsedEvent cause) {
        var data = Values.toJson(target, values);
        OwnerStore.writeOutbox(unit, plan, service, Envelope.build(SyncPlan.str(composition, "model"), kind, service, instance,
                String.valueOf(values.get(key)), version, data, cause == null ? null : cause.correlationId(),
                cause == null ? null : cause.id().toString(), tenant));
    }

    // ------------------------------------------------------------------------------------------------------ maintenance

    /** Writes composites that waited longer than completeness.timeout as {@code incomplete} (onTimeout: mark-incomplete). */
    public List<String> checkCompleteness(Instant now) {
        var written = new ArrayList<String>();
        if (!"mark-incomplete".equals(SyncPlan.map(composition.get("completeness")).get("onTimeout"))) return written;
        try (var unit = new Unit(connection)) {
            var a = new Sql.Args();
            var cutoff = (now == null ? "now()" : a.add(now.toString(), "timestamptz")) + " - (" + a.add(timeoutMs) + " * interval '1 millisecond')";
            var due = unit.query("SELECT " + tenantColumn + ", join_value FROM " + pending + " WHERE first_seen_at <= " + cutoff
                    + " ORDER BY " + tenantColumn + ", join_value FOR UPDATE SKIP LOCKED", a);
            for (var row : due) {
                var tenant = (String) row[0];
                var join = (String) row[1];
                var outcome = recompute(unit, tenant, join, null, true);
                if (outcome.equals("incomplete") || outcome.equals("complete")) written.add(join);
                clearPending(unit, tenant, join);
            }
            unit.commit();
        }
        return written;
    }

    /** One model's rows of one subject, in the service that owns them. */
    public record OwnerRequest(String tenant, String key, String model, String property, String service) {}

    /** How owners are called: over their database (Federation.owners) or their API. */
    public interface Owners {
        /** The rows as they are now. */
        List<OwnerStore.OwnerRow> current(OwnerRequest request);
        /** Publishes the rows to the owner's outbox; returns how many. */
        int publish(OwnerRequest request);
    }

    /**
     * The composite of one subject, checked against its owners. The answer is always built from the owners' rows, never
     * from the stored copy; the {@code reconciliation} column says whether the stored copy agreed. A domain that cannot
     * answer gives null, not the old value. Returns null when every domain answered and none has a row. {@code now} null = database time.
     */
    public Map<String, Object> reconcile(String tenant, String join, Owners owners, Instant now) {
        return reconcile(tenant, join, owners, now, Set.of());
    }

    /** One composite at the consistency the workflow declares. A caller can ask for stricter, never looser. */
    public Map<String, Object> read(String tenant, String join, String workflow, boolean requireVerified, Owners owners, Instant now) {
        var policy = SyncPlan.map(SyncPlan.map(composition.get("consistency")).get(workflow));
        if (policy == null) throw new IllegalArgumentException("unknown workflow '" + workflow + "'");
        var cached = new HashSet<String>();
        for (var model : joinProperty.keySet()) {
            var domain = (String) plan.service(SyncPlan.str(subscriptions.get(model), "from")).get("domain");
            var level = SyncPlan.map(policy.get("domains")).getOrDefault(domain, policy.get("default"));
            if (!requireVerified && "cached".equals(level)) cached.add(model);
        }
        return reconcile(tenant, join, owners, now, cached);
    }

    /** Models in {@code cached} are taken from the stored copy without calling their owner. */
    private Map<String, Object> reconcile(String tenant, String join, Owners owners, Instant now, Set<String> cached) {
        var stored = new LinkedHashMap<String, Map<String, Long>>();
        for (var model : joinProperty.keySet()) stored.put(model, new LinkedHashMap<>());
        var kept = new LinkedHashMap<String, List<Source>>();
        var updated = new LinkedHashMap<String, Instant>();
        for (var model : cached) kept.put(model, new ArrayList<>());
        try (var unit = new Unit(connection)) {
            var a = new Sql.Args();
            for (var row : unit.query("SELECT model, aggregate_id, aggregate_version, CAST(data AS text), CAST(EXTRACT(EPOCH FROM updated_at) * 1000 AS bigint) FROM " + sources + " WHERE " + tenantColumn + " = "
                    + a.add(tenant) + " AND join_value = " + a.add(join) + " AND NOT deleted ORDER BY model, aggregate_id", a)) {
                var model = (String) row[0];
                stored.computeIfAbsent(model, m -> new LinkedHashMap<>()).put((String) row[1], ((Number) row[2]).longValue());
                if (!cached.contains(model)) continue;
                kept.get(model).add(new Source(SyncPlan.map(Json.parse((String) row[3])), false));
                var at = Instant.ofEpochMilli(((Number) row[4]).longValue());
                updated.merge(model, at, (x, y) -> x.isAfter(y) ? x : y);
            }
            unit.commit();
        }
        // No transaction is open while the owners are called.
        var live = new LinkedHashMap<String, List<Source>>();
        var domains = new ArrayList<Map<String, Object>>();
        var unreachable = new HashSet<String>();
        var stale = new ArrayList<String>();
        for (var model : joinProperty.keySet()) {
            var request = request(tenant, join, model);
            var entry = new LinkedHashMap<String, Object>();
            entry.put("model", model);
            entry.put("service", request.service());
            entry.put("stored", stored.get(model));
            if (cached.contains(model)) {
                live.put(model, kept.get(model));
                entry.put("status", "cached");
                entry.put("live", null);
                entry.put("updatedAt", updated.containsKey(model) ? updated.get(model).toString() : null);
                domains.add(entry);
                continue;
            }
            try {
                var rows = owners.current(request);
                var versions = new LinkedHashMap<String, Long>();
                for (var row : rows) versions.put(row.aggregateId(), row.version());
                live.put(model, rows.stream().map(r -> new Source(r.data(), false)).toList());
                entry.put("live", versions);
                var same = versions.equals(stored.get(model));
                entry.put("status", same ? "current" : "stale");
                if (!same) stale.add(model);
            } catch (RuntimeException e) {
                live.put(model, List.of());
                unreachable.add(model);
                entry.put("live", null);
                entry.put("status", "unreachable");
                entry.put("error", e.getMessage());
            }
            domains.add(entry);
        }
        var computed = compose(join, live::get);
        if (unreachable.isEmpty() && live.values().stream().allMatch(List::isEmpty) && stored.values().stream().allMatch(Map::isEmpty))
            return null;
        // A count that could not be read is unknown, even when the domain's other model answered.
        for (var aggregate : SyncPlan.objects(composition.get("aggregates")))
            if (unreachable.contains(SyncPlan.str(aggregate, "count")) || aggregate.get("knownBy") != null && unreachable.contains((String) aggregate.get("knownBy")))
                computed.values().put(SyncPlan.str(aggregate, "property"), null);
        if (!stale.isEmpty()) requestRepublish(tenant, join, stale, owners, now);
        else if (unreachable.isEmpty() && cached.isEmpty() && computed.missing().isEmpty() && !computed.values().containsValue(null))
            forgetBackoff(tenant, join, now);
        var record = new LinkedHashMap<String, Object>();
        record.put(plan.tenantColumn(), tenant);
        computed.values().forEach((p, v) -> record.put(SyncPlan.str(columns.get(p), "column"), v));
        record.put("sync_status", computed.missing().isEmpty() ? "complete" : "incomplete");
        var reconciliation = new LinkedHashMap<String, Object>();
        reconciliation.put("status", !unreachable.isEmpty() ? "unverified" : !stale.isEmpty() ? "refreshed" : !cached.isEmpty() ? "cached" : "current");
        reconciliation.put("checkedAt", (now != null ? now : Instant.now()).toString());
        reconciliation.put("domains", domains);
        record.put("reconciliation", reconciliation);
        return record;
    }

    private OwnerRequest request(String tenant, String join, String model) {
        return new OwnerRequest(tenant, join, model, joinProperty.get(model), SyncPlan.str(subscriptions.get(model), "from"));
    }

    /** Lets the stored copy catch up through the owner's outbox, at most once per backoff period. */
    private void requestRepublish(String tenant, String join, List<String> models, Owners owners, Instant now) {
        try (var unit = new Unit(connection)) {
            var claimed = claim(unit, tenant, join, time(unit, now));
            unit.commit();
            if (!claimed) return;
        }
        for (var model : models) {
            try {
                owners.publish(request(tenant, join, model));
            } catch (RuntimeException e) {
                // the answer is already right; the next claim tries again
                System.getLogger("foundgine.sync").log(System.Logger.Level.WARNING, "republish of " + model + " " + tenant + "/" + join + " failed", e);
            }
        }
    }

    /** A subject that matches its owners, and whose wait is over, starts from the shortest wait the next time. */
    private void forgetBackoff(String tenant, String join, Instant now) {
        try (var unit = new Unit(connection)) {
            var at = time(unit, now);
            var a = new Sql.Args();
            unit.exec("DELETE FROM " + repairsTable() + " WHERE " + tenantColumn + " = " + a.add(tenant) + " AND join_value = " + a.add(join)
                    + " AND next_at <= CAST(" + a.add(at) + " AS timestamptz)", a);
            unit.commit();
        }
    }

    private String repairsTable() {
        return Sql.q(SyncPlan.str(service, "schema"), SyncPlan.str(SyncPlan.map(composition.get("repair")), "table"));
    }

    private String time(Unit unit, Instant now) {
        var a = new Sql.Args();
        return (String) unit.one("SELECT CAST(COALESCE(CAST(" + a.add(now == null ? null : now.toString()) + " AS timestamptz), now()) AS text)", a)[0];
    }

    private boolean claim(Unit unit, String tenant, String join, String at) {
        var repair = SyncPlan.map(composition.get("repair"));
        long retry = ((Number) repair.get("retryAfterMs")).longValue();
        long longest = ((Number) repair.get("maxRetryAfterMs")).longValue();
        var a = new Sql.Args();
        var sql = "INSERT INTO " + repairsTable() + " AS r (" + tenantColumn + ", join_value, attempts, next_at) VALUES (" + a.add(tenant) + ", "
                + a.add(join) + ", 1, CAST(" + a.add(at) + " AS timestamptz) + " + a.add(retry) + " * interval '1 millisecond') "
                + "ON CONFLICT (" + tenantColumn + ", join_value) DO UPDATE SET attempts = r.attempts + 1, next_at = CAST("
                + a.add(at) + " AS timestamptz) + LEAST(" + a.add(retry) + " * power(2, LEAST(r.attempts, 20)), " + a.add(longest)
                + ") * interval '1 millisecond' WHERE r.next_at <= CAST(" + a.add(at) + " AS timestamptz) RETURNING attempts";
        return unit.one(sql, a) != null;
    }

    /**
     * The rows to ask owners for again: for each due subject, every model it has never received a row of (a deleted row
     * counts as received). Claiming starts the subject's backoff, so each request is made once. {@code now} null = database time.
     */
    public List<OwnerRequest> claimRepairs(Instant now) {
        int batch = ((Number) SyncPlan.map(composition.get("repair")).get("batchSize")).intValue();
        var repairs = repairsTable();
        var unfilled = new StringBuilder("sync_status = 'incomplete'");
        for (var c : columns.entrySet())
            if (!c.getKey().equals(key)) unfilled.append(" OR ").append(Sql.q(SyncPlan.str(c.getValue(), "column"))).append(" IS NULL");
        var requests = new ArrayList<OwnerRequest>();
        try (var unit = new Unit(connection)) {
            var at = time(unit, now);
            var subjects = unit.query("SELECT " + tenantColumn + ", " + Sql.q(SyncPlan.str(columns.get(key), "column")) + " FROM " + targetTable
                    + " WHERE " + unfilled + " UNION SELECT " + tenantColumn + ", join_value FROM " + pending + " ORDER BY 1, 2");
            var wanted = new LinkedHashMap<List<String>, List<String>>();
            for (var subject : subjects) {
                var tenant = (String) subject[0];
                var join = (String) subject[1];
                var missing = new ArrayList<String>();
                for (var part : SyncPlan.objects(composition.get("parts")))
                    if (sources(unit, tenant, SyncPlan.str(part, "model"), join, true).isEmpty()) missing.add(SyncPlan.str(part, "model"));
                for (var aggregate : SyncPlan.objects(composition.get("aggregates")))
                    if (aggregate.get("knownBy") != null && missing.contains((String) aggregate.get("knownBy")))
                        missing.add(SyncPlan.str(aggregate, "count"));
                if (!missing.isEmpty()) wanted.put(List.of(tenant, join), missing);
            }
            // A subject that needs nothing, and whose wait is over, starts from the shortest wait the next time.
            var due = new Sql.Args();
            for (var row : unit.query("SELECT " + tenantColumn + ", join_value FROM " + repairs + " WHERE next_at <= CAST(" + due.add(at) + " AS timestamptz)", due)) {
                if (wanted.containsKey(List.of((String) row[0], (String) row[1]))) continue;
                var d = new Sql.Args();
                unit.exec("DELETE FROM " + repairs + " WHERE " + tenantColumn + " = " + d.add(row[0]) + " AND join_value = " + d.add(row[1]), d);
            }
            int claimed = 0;
            for (var entry : wanted.entrySet()) {
                if (claimed >= batch) break;
                var tenant = entry.getKey().get(0);
                var join = entry.getKey().get(1);
                if (!claim(unit, tenant, join, at)) continue;
                claimed++;
                for (var model : entry.getValue()) requests.add(request(tenant, join, model));
            }
            unit.commit();
        }
        return requests;
    }

    /** Recomputes every composite from the stored source state (after a code fix or a lost projection table). */
    public int rebuild() {
        try (var unit = new Unit(connection)) {
            var rows = unit.query("SELECT DISTINCT " + tenantColumn + ", join_value FROM " + sources + " WHERE join_value IS NOT NULL UNION SELECT "
                    + tenantColumn + ", " + Sql.q(SyncPlan.str(columns.get(key), "column")) + " FROM " + targetTable + " ORDER BY 1, 2");
            for (var row : rows) recompute(unit, (String) row[0], (String) row[1], null, false);
            unit.commit();
            return rows.size();
        }
    }

    /** Clears the projection, its source state, pending and inbox (a full replay from the topics follows). */
    public void reset() {
        try (var unit = new Unit(connection)) {
            for (var table : List.of(targetTable, sources, pending, inbox, repairsTable())) unit.exec("DELETE FROM " + table);
            unit.commit();
        }
    }
}
