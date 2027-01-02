package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Wires the plan to databases and a transport: one connection per service database, the relay per publishing service and the
 * projection consumer per composing service. The module has no third-party dependency, so the host supplies the connection factory
 * (a PostgreSQL JDBC driver: {@code id -> DriverManager.getConnection(Federation.connectionString(plan, id))}) and the transport
 * (a Kafka adapter behind {@link Transport}).
 */
public final class Federation implements AutoCloseable {
    private final SyncPlan plan;
    private final Transport transport;
    private final Function<String, Connection> connect;
    private final Path definitions;
    private final Map<String, Connection> connections = new LinkedHashMap<>();

    public Federation(SyncPlan plan, Transport transport, Function<String, Connection> connect, Path definitions) {
        this.plan = plan;
        this.transport = transport;
        this.connect = connect;
        this.definitions = definitions;
    }

    public static Federation memory(SyncPlan plan, Function<String, Connection> connect, Path definitions) {
        return new Federation(plan, new MemoryTransport(plan.partitions()), connect, definitions);
    }

    public SyncPlan plan() { return plan; }

    public Transport transport() { return transport; }

    public Connection conn(String serviceId) { return connections.computeIfAbsent(serviceId, connect); }

    @Override
    public void close() {
        for (var c : connections.values()) {
            try { c.close(); } catch (java.sql.SQLException ignored) { /* closing at shutdown */ }
        }
        connections.clear();
    }

    public List<String> publishers() {
        return plan.serviceIds().stream().filter(s -> plan.service(s).get("outbox") != null).toList();
    }

    public List<String> composers() {
        return plan.serviceIds().stream().filter(s -> plan.service(s).get("composition") != null).toList();
    }

    public static String instanceId(String serviceId) {
        var configured = System.getenv("FOUNDGINE_INSTANCE_ID");
        if (configured != null && !configured.isEmpty()) return configured;
        String host;
        try { host = InetAddress.getLocalHost().getHostName(); } catch (IOException e) { host = "localhost"; }
        return serviceId + "-" + host + "-" + ProcessHandle.current().pid();
    }

    /** The connection string of a service's database, from the environment variable the plan names. */
    public static String connectionString(SyncPlan plan, String serviceId) {
        var database = SyncPlan.map(plan.service(serviceId).get("database"));
        var env = SyncPlan.str(database, "environment");
        var value = System.getenv(env);
        if (value == null || value.isEmpty())
            throw new PlanException("set " + env + " to the connection string of " + SyncPlan.str(database, "secretRef") + " (service " + serviceId + ")");
        return value;
    }

    public List<TopicSpec> topics() {
        var file = plan.generatedDirectory().resolve("kafka").resolve("topics.v1.json");
        try {
            var topics = SyncPlan.objects(SyncPlan.map(Json.parse(Files.readString(file, StandardCharsets.UTF_8))).get("topics"));
            var result = new ArrayList<TopicSpec>();
            for (var t : topics) result.add(new TopicSpec(SyncPlan.str(t, "name"), ((Number) t.get("partitions")).intValue()));
            return result;
        } catch (IOException e) {
            throw new PlanException("cannot read " + file + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------------------ steps

    public Map<String, List<String>> migrate(List<String> services) {
        var result = new LinkedHashMap<String, List<String>>();
        for (var s : services != null ? services : plan.serviceIds()) result.put(s, Migrator.migrate(conn(s), plan, s));
        return result;
    }

    public int ensureTopics() {
        var topics = topics();
        transport.ensureTopics(topics);
        return topics.size();
    }

    public Map<String, Integer> seed(List<String> services, List<String> tenants) {
        var result = new LinkedHashMap<String, Integer>();
        for (var s : services != null ? services : publishers()) result.put(s, Seeder.seed(plan, s, conn(s), instanceId(s), definitions, tenants));
        return result;
    }

    public Map<String, Integer> relay(List<String> services) {
        var result = new LinkedHashMap<String, Integer>();
        for (var s : services != null ? services : publishers()) result.put(s, new OutboxRelay(plan, s, conn(s), transport).drain());
        return result;
    }

    public ProjectionConsumer consumer(String serviceId) {
        var id = serviceId != null ? serviceId : composers().get(0);
        return new ProjectionConsumer(plan, id, conn(id), transport, instanceId(id));
    }

    public Map<String, Integer> consume(String serviceId, int idlePolls, Duration pollTimeout) {
        var projection = consumer(serviceId);
        int handled = projection.run(null, null, idlePolls, pollTimeout);
        var result = new LinkedHashMap<String, Integer>(projection.stats());
        result.put("handled", handled);
        return result;
    }

    /** Default owner calls, through the owners' databases. Pass another {@code Owners} to go through their APIs. */
    public ProjectionConsumer.Owners owners() {
        return new ProjectionConsumer.Owners() {
            private OwnerStore store(ProjectionConsumer.OwnerRequest r) {
                return new OwnerStore(plan, r.service(), conn(r.service()), instanceId(r.service()));
            }

            @Override
            public java.util.List<OwnerStore.OwnerRow> current(ProjectionConsumer.OwnerRequest r) {
                return store(r).current(r.model(), r.tenant(), r.property(), r.key());
            }

            @Override
            public int publish(ProjectionConsumer.OwnerRequest r) {
                return store(r).snapshot(r.model(), null, r.tenant(), r.property(), r.key());
            }
        };
    }

    /** One composite, reconciled against its owners ({@link ProjectionConsumer#reconcile}). */
    public Map<String, Object> query(String tenant, String key, ProjectionConsumer.Owners owners, java.time.Instant now) {
        return consumer(null).reconcile(tenant, key, owners != null ? owners : owners(), now);
    }

    /** One composite at the workflow's declared consistency ({@link ProjectionConsumer#read}). */
    public Map<String, Object> read(String tenant, String key, String workflow, boolean requireVerified,
                                    ProjectionConsumer.Owners owners, java.time.Instant now) {
        return consumer(null).read(tenant, key, workflow, requireVerified, owners != null ? owners : owners(), now);
    }

    public record RepairResult(int requested, int republished, java.util.List<String> failed) {}

    /** Asks each owner to publish the rows the composite lacks; they arrive as ordinary events. */
    public RepairResult repair(ProjectionConsumer.Owners owners, java.time.Instant now) {
        var ask = owners != null ? owners : owners();
        var requests = consumer(null).claimRepairs(now);
        int republished = 0;
        var failed = new java.util.ArrayList<String>();
        for (var r : requests) {
            try {
                republished += ask.publish(r);
            } catch (RuntimeException e) { // an owner that is down is asked again after the backoff
                failed.add(r.service() + " " + r.model() + " " + r.tenant() + "/" + r.key() + ": " + e.getMessage());
            }
        }
        return new RepairResult(requests.size(), republished, failed);
    }
}
