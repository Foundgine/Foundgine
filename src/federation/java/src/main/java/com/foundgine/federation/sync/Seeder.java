package com.foundgine.federation.sync;

import com.foundgine.federation.Yaml;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the domain's demo rows through the owner write path, so each produces an event. domains/&lt;domain&gt;/data.yaml is tenant
 * dev-tenant and data.&lt;tenant&gt;.yaml another tenant; {@code tenants} narrows the seed to some of them.
 */
public final class Seeder {
    private Seeder() {}

    public static int seed(SyncPlan plan, String serviceId, Connection connection, String instance, Path definitions, Collection<String> tenants) {
        var service = plan.service(serviceId);
        var domain = SyncPlan.strOrNull(service, "domain");
        if (domain == null || domain.isEmpty()) return 0;
        var store = new OwnerStore(plan, serviceId, connection, instance);
        int written = 0;
        for (var entry : Tenancy.dataFiles(definitions.resolve("domains").resolve(domain)).entrySet()) {
            if (tenants != null && !tenants.contains(entry.getKey())) continue;
            Object root;
            try { root = Yaml.parse(Files.readString(entry.getValue(), StandardCharsets.UTF_8)); }
            catch (IOException e) { throw new PlanException("cannot read " + entry.getValue() + ": " + e.getMessage()); }
            var rows = root instanceof Map<?, ?> m && m.get("data") instanceof Map<?, ?> d ? d : Map.of();
            for (var table : SyncPlan.objects(service.get("tables"))) { // plan order: referenced tables first within a service
                if (!(rows.get(SyncPlan.str(table, "name")) instanceof List<?> items)) continue;
                for (var item : items) {
                    if (!(item instanceof Map<?, ?> raw)) continue;
                    var row = new LinkedHashMap<String, Object>();
                    raw.forEach((k, v) -> row.put((String) k, v));
                    if (store.upsert(SyncPlan.str(table, "model"), row, entry.getKey()) != null) written++;
                }
            }
        }
        return written;
    }
}
