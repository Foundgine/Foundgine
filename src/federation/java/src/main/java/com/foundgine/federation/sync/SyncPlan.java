package com.foundgine.federation.sync;

import com.foundgine.workflow.Json;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** codegen/output/<set>/sync/sync-plan.v1.json: services, tables, subscriptions, composition and the tenancy rules, as the generator wrote them. */
public final class SyncPlan {
    private final Map<String, Object> data;
    private final Path path;
    private final Map<String, Map<String, Object>> services = new LinkedHashMap<>();
    private final Map<String, Map<String, Object>> tables = new LinkedHashMap<>();

    public SyncPlan(Map<String, Object> data, Path path) {
        if (!isInt(data.get("schemaVersion"), 1)) throw new PlanException("unsupported sync plan schemaVersion " + data.get("schemaVersion"));
        var envelope = map(data.get("envelope"));
        var tenancy = map(data.get("tenancy"));
        Object envelopeVersion = envelope == null ? null : envelope.get("schemaVersion");
        if (!isInt(envelopeVersion, Tenancy.ENVELOPE_VERSION) || tenancy == null || !(tenancy.get("column") instanceof String c) || c.isEmpty())
            throw new PlanException("sync plan envelope schemaVersion " + envelopeVersion + " is not the tenant-aware version "
                    + Tenancy.ENVELOPE_VERSION + ": regenerate it with src/federation/tools/sync_codegen.py");
        this.data = data;
        this.path = path;
        for (var service : objects(data.get("services"))) {
            services.put(str(service, "id"), service);
            for (var table : objects(service.get("tables"))) tables.put(str(table, "model"), table);
        }
    }

    public static SyncPlan load(Path path) {
        try {
            return new SyncPlan(map(Json.parse(Files.readString(path, StandardCharsets.UTF_8))), path);
        } catch (IOException e) {
            throw new PlanException("cannot read sync plan " + path + ": " + e.getMessage());
        }
    }

    public Map<String, Object> data() { return data; }

    public Path path() { return path; }

    /** The directory of the generated files (codegen/output/<set>/sync/), next to the plan. */
    public Path generatedDirectory() {
        if (path == null) throw new PlanException("plan has no path");
        return path.toAbsolutePath().getParent();
    }

    public String fingerprint() { return str(data, "fingerprint"); }

    public String tenantColumn() { return str(map(data.get("tenancy")), "column"); }

    public List<String> serviceIds() { return new ArrayList<>(services.keySet()); }

    public int maxAttempts() { return ((Number) map(data.get("consumers")).get("maxAttempts")).intValue(); }

    public int relayBatchSize() { return ((Number) map(data.get("relay")).get("batchSize")).intValue(); }

    public long relayIntervalMs() { return ((Number) map(data.get("relay")).get("intervalMs")).longValue(); }

    public int partitions() { return ((Number) map(data.get("transport")).get("partitions")).intValue(); }

    public Map<String, Object> service(String id) {
        var service = services.get(id);
        if (service == null) throw new PlanException("unknown service '" + id + "'");
        return service;
    }

    public Map<String, Object> table(String model) {
        var table = tables.get(model);
        if (table == null) throw new PlanException("unknown model '" + model + "'");
        return table;
    }

    /** Accepts 'Customer' or 'Customer@v1' for a model the service owns. */
    public String modelId(Map<String, Object> service, String name) {
        for (var table : objects(service.get("tables")))
            if (name.equals(table.get("model")) || name.equals(table.get("name"))) return str(table, "model");
        throw new PlanException("service '" + service.get("id") + "' does not own model '" + name + "'");
    }

    public String deadLetterTopic(String topic) { return topic + str(map(data.get("consumers")), "deadLetterSuffix"); }

    // ------------------------------------------------------------------------------------------------ JSON readers

    private static boolean isInt(Object value, int expected) { return value instanceof Number n && n.intValue() == expected && new BigDecimal(n.toString()).stripTrailingZeros().scale() <= 0; }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object value) { return value instanceof Map<?, ?> m ? (Map<String, Object>) m : null; }

    public static String str(Map<String, Object> node, String key) {
        if (node != null && node.get(key) instanceof String s) return s;
        throw new PlanException("missing '" + key + "' in sync plan");
    }

    public static String strOrNull(Map<String, Object> node, String key) { return node != null && node.get(key) instanceof String s ? s : null; }

    public static List<Map<String, Object>> objects(Object array) {
        var result = new ArrayList<Map<String, Object>>();
        if (array instanceof List<?> list) for (var item : list) result.add(map(item));
        return result;
    }

    public static List<String> strings(Object array) {
        var result = new ArrayList<String>();
        if (array instanceof List<?> list) for (var item : list) result.add((String) item);
        return result;
    }

    public static boolean bool(Map<String, Object> node, String key) { return Boolean.TRUE.equals(node.get(key)); }
}
