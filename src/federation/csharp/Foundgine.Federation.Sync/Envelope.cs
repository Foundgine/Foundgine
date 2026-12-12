using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>An accepted, validated event envelope (version 2: tenant is required).</summary>
public sealed class ParsedEvent
{
    public required JsonObject Raw { get; init; }
    public required Guid Id { get; init; }
    public required string Tenant { get; init; }
    public required string Model { get; init; }
    public required string OriginService { get; init; }
    public required string OriginInstance { get; init; }
    public required string AggregateId { get; init; }
    public required long Version { get; init; }
    public required string Kind { get; init; }
    public required JsonObject Data { get; init; }
    public string? CorrelationId => Raw["correlationId"] is JsonValue v && v.TryGetValue<string>(out var s) ? s : null;
}

public static class Envelope
{
    public static readonly string[] RequiredFields = ["id", "type", "schemaVersion", "tenant", "model", "origin", "aggregate", "timestamp", "data"];
    private static readonly string[] Kinds = ["upserted", "deleted", "snapshot"];

    public static JsonObject Build(string model, string kind, JsonObject service, string instance, string aggregate, long version,
        JsonObject data, string? correlationId, string? causationId, string tenant)
    {
        var at = model.IndexOf('@');
        var name = at < 0 ? model : model[..at];
        var modelVersion = at < 0 ? "" : model[(at + 1)..];
        var id = Guid.NewGuid().ToString();
        return new JsonObject
        {
            ["id"] = id,
            ["type"] = $"{name}.{kind}",
            ["schemaVersion"] = Tenancy.EnvelopeVersion,
            ["tenant"] = Tenancy.Check(tenant),
            ["model"] = new JsonObject { ["name"] = name, ["version"] = modelVersion },
            ["origin"] = new JsonObject { ["serviceId"] = service.Str("id"), ["instanceId"] = instance },
            ["aggregate"] = new JsonObject { ["id"] = aggregate, ["version"] = version },
            ["correlationId"] = correlationId ?? id,
            ["causationId"] = causationId,
            ["timestamp"] = DateTime.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", CultureInfo.InvariantCulture),
            ["data"] = data,
        };
    }

    public static string Kind(JsonObject envelope)
    {
        var type = envelope["type"]!.GetValue<string>();
        return type[(type.LastIndexOf('.') + 1)..];
    }

    public static ParsedEvent Parse(byte[] value)
    {
        JsonObject root;
        try
        {
            var node = JsonNode.Parse(value);
            root = node as JsonObject ?? throw new InvalidEventException("envelope is not an object");
        }
        catch (JsonException error) { throw new InvalidEventException($"not JSON: {error.Message}"); }
        var missing = RequiredFields.Where(f => !root.ContainsKey(f)).ToList();
        if (missing.Count > 0) throw new InvalidEventException($"envelope fields missing: [{string.Join(", ", missing)}]");
        if (!IsInteger(root["schemaVersion"], out var schema) || schema != Tenancy.EnvelopeVersion)
            throw new InvalidEventException($"unsupported envelope schemaVersion {root["schemaVersion"]?.ToJsonString()}");
        try
        {
            if (!Guid.TryParse(Text(root["id"]), out var id)) throw new FormatException("id is not a UUID");
            if (root["tenant"] is not JsonValue tenantNode || !tenantNode.TryGetValue<string>(out var tenantText))
                throw new ArgumentException("tenant is not a string");
            var tenant = Tenancy.Check(tenantText);
            var model = root["model"]!.AsObject();
            var origin = root["origin"]!.AsObject();
            var aggregate = root["aggregate"]!.AsObject();
            if (!IsInteger(aggregate["version"], out var version)) throw new FormatException("aggregate version is not an integer");
            var type = Text(root["type"]);
            var kind = type[(type.LastIndexOf('.') + 1)..];
            if (!Kinds.Contains(kind)) throw new InvalidEventException($"unknown event type '{type}'");
            if (root["data"] is not JsonObject data) throw new InvalidEventException("data is not an object");
            return new ParsedEvent
            {
                Raw = root, Id = id, Tenant = tenant, Kind = kind, Data = data, Version = version,
                Model = $"{Text(model["name"])}@{Text(model["version"])}",
                OriginService = Text(origin["serviceId"]), OriginInstance = Text(origin["instanceId"]),
                AggregateId = Text(aggregate["id"]),
            };
        }
        catch (InvalidEventException) { throw; }
        catch (Exception error) when (error is ArgumentException or FormatException or NullReferenceException or InvalidOperationException
                                          or KeyNotFoundException or JsonException)
        {
            throw new InvalidEventException($"malformed envelope: {error.GetType().Name}: {error.Message}");
        }
    }

    private static string Text(JsonNode? node) =>
        node is JsonValue v ? (v.TryGetValue<string>(out var s) ? s : v.ToJsonString()) : throw new FormatException("expected a scalar");

    private static bool IsInteger(JsonNode? node, out long value)
    {
        value = 0;
        if (node is not JsonValue v) return false;
        if (v.TryGetValue<long>(out value)) return true;
        return v.TryGetValue<string>(out var s) && long.TryParse(s, NumberStyles.Integer, CultureInfo.InvariantCulture, out value);
    }
}
