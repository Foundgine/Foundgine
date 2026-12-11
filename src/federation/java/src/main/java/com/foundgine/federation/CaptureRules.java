package com.foundgine.federation;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Federation-specific rules for integration/capture.yaml: Debezium captures the transactional outbox table of every service that
 * publishes events. Same lines as capture_errors in tools/platform_check.py (the shared platform rules do not cover this file).
 * Active when enterprise.yaml declares a `capture` file next to `services`.
 */
final class CaptureRules {
    private CaptureRules() {}

    static List<String> check(Path root, Map<String, Object> enterprise) {
        var errors = new ArrayList<String>();
        if (enterprise.get("capture") == null || enterprise.get("services") == null) return errors;
        var capture = Definitions.map(Definitions.map(Definitions.read(root.resolve(Definitions.req(enterprise, "capture"))), "capture").get("capture"), "capture");
        var servicesDoc = Definitions.map(Definitions.read(root.resolve(Definitions.req(enterprise, "services"))), "services");
        var services = new LinkedHashMap<String, Map<String, Object>>();
        for (var s : Definitions.maps(servicesDoc.get("services"), "services")) services.put(Definitions.req(s, "id"), s);
        var seen = new HashSet<String>();
        var tables = new HashMap<String, String>();
        var entries = Definitions.maps(capture.get("services"), "capture services");
        for (int i = 0; i < entries.size(); i++) {
            var base = "$.capture.services[" + i + "]";
            var sid = Definitions.req(entries.get(i), "service");
            if (!seen.add(sid)) errors.add("[capture-duplicate-service] " + base + ".service: service '" + sid + "' is captured more than once.");
            var service = services.get(sid);
            if (service == null) errors.add("[capture-unknown-service] " + base + ".service: unknown service '" + sid + "'.");
            else if (service.get("events") == null)
                errors.add("[capture-service-without-events] " + base + ".service: service '" + sid + "' declares no events, so there is nothing to capture.");
            var table = Definitions.req(entries.get(i), "outboxTable");
            if (tables.containsKey(table))
                errors.add("[capture-duplicate-outbox-table] " + base + ".outboxTable: outbox table '" + table + "' is already captured for service '" + tables.get(table) + "'.");
            tables.putIfAbsent(table, sid);
            if (service != null && service.get("persistence") instanceof Map<?, ?> p && p.get("inbox") instanceof Map<?, ?> inbox && table.equals(inbox.get("table")))
                errors.add("[capture-outbox-is-inbox] " + base + ".outboxTable: '" + table + "' is also the inbox table of service '" + sid + "'.");
        }
        for (var service : services.values())
            if (service.get("events") != null && !seen.contains(Definitions.req(service, "id")))
                errors.add("[capture-missing-service] $.capture.services: service '" + Definitions.req(service, "id") + "' publishes events but has no captured outbox table.");
        return errors;
    }
}
