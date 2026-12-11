package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;

/**
 * Outbox poller: relays unpublished outbox rows to the service's events topic (at-least-once). Rows are locked with SKIP LOCKED,
 * published, flushed and only then marked published in the same transaction. The production alternative is the generated Debezium
 * outbox connector; never run both against one database.
 */
public final class OutboxRelay {
    private final SyncPlan plan;
    private final Connection connection;
    private final Transport transport;
    private final String table;

    public OutboxRelay(SyncPlan plan, String serviceId, Connection connection, Transport transport) {
        var service = plan.service(serviceId);
        var outbox = SyncPlan.map(service.get("outbox"));
        if (outbox == null) throw new IllegalArgumentException("service '" + serviceId + "' publishes no events");
        this.plan = plan;
        this.connection = connection;
        this.transport = transport;
        this.table = Sql.q(SyncPlan.str(service, "schema"), SyncPlan.str(outbox, "table"));
    }

    public int publishPending(Integer limit) {
        try (var unit = new Unit(connection)) {
            var args = new Sql.Args();
            var rows = unit.query("SELECT CAST(id AS text), event_key, topic, CAST(payload AS text) FROM " + table
                    + " WHERE published_at IS NULL ORDER BY sequence LIMIT " + args.add((long) (limit != null ? limit : plan.relayBatchSize()))
                    + " FOR UPDATE SKIP LOCKED", args);
            if (rows.isEmpty()) return 0;
            for (var row : rows)
                transport.publish((String) row[2], (String) row[1], Json.canonical(Json.parse((String) row[3])).getBytes(StandardCharsets.UTF_8));
            transport.flush(); // throws on any failed delivery -> close rolls back -> rows stay unpublished
            var mark = new Sql.Args();
            var ids = new ArrayList<String>();
            for (var row : rows) ids.add(mark.add(row[0], "uuid"));
            unit.exec("UPDATE " + table + " SET published_at = now() WHERE id IN (" + String.join(", ", ids) + ")", mark);
            unit.commit();
            return rows.size();
        }
    }

    public int drain() {
        int total = 0, count;
        while ((count = publishPending(null)) > 0) total += count;
        return total;
    }
}
