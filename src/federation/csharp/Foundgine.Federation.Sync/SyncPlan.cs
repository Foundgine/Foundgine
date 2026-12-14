using System.Text.Json;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>codegen/output/&lt;set&gt;/sync/sync-plan.v1.json: services, tables, subscriptions, composition and the tenancy rules, as the generator wrote them.</summary>
public sealed class SyncPlan
{
    public JsonObject Data { get; }
    public string? Path { get; }
    private readonly Dictionary<string, JsonObject> services = new(StringComparer.Ordinal);
    private readonly Dictionary<string, (JsonObject Service, JsonObject Table)> tables = new(StringComparer.Ordinal);

    public SyncPlan(JsonObject data, string? path = null)
    {
        if (data["schemaVersion"]?.GetValue<int>() != 1)
            throw new PlanException($"unsupported sync plan schemaVersion {data["schemaVersion"]}");
        var envelopeVersion = data["envelope"]?["schemaVersion"]?.GetValue<int>();
        if (envelopeVersion != Tenancy.EnvelopeVersion || string.IsNullOrEmpty(data["tenancy"]?["column"]?.GetValue<string>()))
            throw new PlanException($"sync plan envelope schemaVersion {envelopeVersion} is not the tenant-aware version " +
                                    $"{Tenancy.EnvelopeVersion}: regenerate it with src/federation/tools/sync_codegen.py");
        Data = data;
        Path = path;
        foreach (var s in data["services"]!.AsArray())
        {
            var service = s!.AsObject();
            services[service.Str("id")] = service;
            foreach (var table in service["tables"].Objects()) tables[table.Str("model")] = (service, table);
        }
    }

    public static SyncPlan Load(string path) =>
        new(JsonNode.Parse(File.ReadAllText(path), documentOptions: new JsonDocumentOptions { AllowTrailingCommas = false })!.AsObject(), path);

    /// <summary>The directory of the generated files (codegen/output/&lt;set&gt;/sync/), next to the plan.</summary>
    public string GeneratedDirectory => System.IO.Path.GetDirectoryName(System.IO.Path.GetFullPath(Path ?? throw new PlanException("plan has no path")))!;

    public string Fingerprint => Data.Str("fingerprint");
    public string TenantColumn => Data["tenancy"]!.Str("column");
    public IEnumerable<string> ServiceIds => services.Keys;
    public int MaxAttempts => Data["consumers"]!["maxAttempts"]!.GetValue<int>();
    public int RelayBatchSize => Data["relay"]!["batchSize"]!.GetValue<int>();
    public int Partitions => Data["transport"]!["partitions"]!.GetValue<int>();

    public JsonObject Service(string id) =>
        services.TryGetValue(id, out var service) ? service : throw new PlanException($"unknown service '{id}'");

    public JsonObject Table(string model) =>
        tables.TryGetValue(model, out var t) ? t.Table : throw new PlanException($"unknown model '{model}'");

    /// <summary>Accepts 'Customer' or 'Customer@v1' for a model the service owns.</summary>
    public string ModelId(JsonObject service, string name)
    {
        foreach (var table in service["tables"].Objects())
            if (name == table.Str("model") || name == table.Str("name")) return table.Str("model");
        throw new PlanException($"service '{service.Str("id")}' does not own model '{name}'");
    }

    public string DeadLetterTopic(string topic) => topic + Data["consumers"]!.Str("deadLetterSuffix");

    /// <summary>Environment variable that holds the connection string of a service's database.</summary>
    public string ConnectionEnvironment(string serviceId) => Service(serviceId)["database"]!.Str("environment");
}

/// <summary>Small readers over the plan's JSON nodes.</summary>
public static class J
{
    public static string Str(this JsonNode node, string key) =>
        node[key]?.GetValue<string>() ?? throw new PlanException($"missing '{key}' in sync plan");

    public static string? StrOrNull(this JsonNode node, string key) => node[key] is JsonValue v ? v.GetValue<string>() : null;

    public static IEnumerable<JsonObject> Objects(this JsonNode? array) =>
        array is JsonArray a ? a.Select(n => n!.AsObject()) : Enumerable.Empty<JsonObject>();

    public static IEnumerable<string> Strings(this JsonNode? array) =>
        array is JsonArray a ? a.Select(n => n!.GetValue<string>()) : Enumerable.Empty<string>();
}
