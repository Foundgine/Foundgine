using D = Foundgine.Federation.FederationDefinitions;

namespace Foundgine.Federation;

/// <summary>
/// Federation-specific rules for integration/capture.yaml: Debezium captures the transactional outbox table of every service that
/// publishes events. Same lines as capture_errors in tools/platform_check.py and the Java CaptureRules. Active when enterprise.yaml
/// declares a `capture` file next to `services`. UNCOMPILED: written without a .NET SDK in the sandbox.
/// </summary>
internal static class CaptureRules
{
    public static List<string> Check(string root, Dictionary<string, object?> enterprise)
    {
        var errors = new List<string>();
        if (enterprise.GetValueOrDefault("capture") is null || enterprise.GetValueOrDefault("services") is null) return errors;
        var capture = D.Map(D.Map(D.Read(Path.Combine(root, D.Req(enterprise, "capture"))), "capture").GetValueOrDefault("capture"), "capture");
        var servicesDoc = D.Map(D.Read(Path.Combine(root, D.Req(enterprise, "services"))), "services");
        var services = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal);
        var order = new List<string>();
        foreach (var s in D.Maps(servicesDoc.GetValueOrDefault("services"), "services"))
        {
            var id = D.Req(s, "id");
            if (!services.ContainsKey(id)) order.Add(id);
            services[id] = s;
        }
        var seen = new HashSet<string>(StringComparer.Ordinal);
        var tables = new Dictionary<string, string>(StringComparer.Ordinal);
        var entries = D.Maps(capture.GetValueOrDefault("services"), "capture services");
        for (var i = 0; i < entries.Count; i++)
        {
            var baseline = $"$.capture.services[{i}]";
            var sid = D.Req(entries[i], "service");
            if (!seen.Add(sid)) errors.Add($"[capture-duplicate-service] {baseline}.service: service '{sid}' is captured more than once.");
            services.TryGetValue(sid, out var service);
            if (service is null) errors.Add($"[capture-unknown-service] {baseline}.service: unknown service '{sid}'.");
            else if (service.GetValueOrDefault("events") is null)
                errors.Add($"[capture-service-without-events] {baseline}.service: service '{sid}' declares no events, so there is nothing to capture.");
            var table = D.Req(entries[i], "outboxTable");
            if (tables.TryGetValue(table, out var existing))
                errors.Add($"[capture-duplicate-outbox-table] {baseline}.outboxTable: outbox table '{table}' is already captured for service '{existing}'.");
            tables.TryAdd(table, sid);
            if (service?.GetValueOrDefault("persistence") is Dictionary<string, object?> persistence
                && persistence.GetValueOrDefault("inbox") is Dictionary<string, object?> inbox && inbox.GetValueOrDefault("table") as string == table)
                errors.Add($"[capture-outbox-is-inbox] {baseline}.outboxTable: '{table}' is also the inbox table of service '{sid}'.");
        }
        foreach (var id in order)
            if (services[id].GetValueOrDefault("events") is not null && !seen.Contains(id))
                errors.Add($"[capture-missing-service] $.capture.services: service '{id}' publishes events but has no captured outbox table.");
        return errors;
    }
}
