using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Canonical model IR v1: the language-neutral, resolved form of a validated YAML schemaVersion 1 document.
/// Port of <c>codegen/foundgine_aot/canonical_ir.py</c>; output must be byte-identical to the Python and Java
/// builders (golden files in <c>src/conformance/configuration/ir/</c>).
/// </summary>
public static class FoundgineCanonicalIr
{
    public const string Format = "foundgine.canonical-ir";
    public const int Version = 1;

    /// <summary>Builds the canonical IR JSON (without a trailing newline) from a compiled document.</summary>
    public static string Compile(JsonObject document, string sourceFingerprint) =>
        CanonicalJson(Build(document, sourceFingerprint));

    public static JsonObject Build(JsonObject document, string sourceFingerprint)
    {
        if (document["schemaVersion"]?.ToJsonString() != "1")
            throw new ArgumentException("canonical IR v1 requires schemaVersion 1.", nameof(document));

        var versions = new Dictionary<string, List<string>>(StringComparer.Ordinal);
        foreach (var model in Items(document["models"]))
        {
            var name = Text(model["name"]);
            if (!versions.TryGetValue(name, out var list)) versions[name] = list = [];
            list.Add(Text(model["version"]));
        }

        var integrations = Items(document["integrations"]).ToList();
        var dbByModel = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        foreach (var integration in integrations.Where(x => Text(x["kind"]) == "db"))
            dbByModel[Text(integration["model"])] = (JsonObject)integration["db"]!;

        var assets = Items(document["assets"]).Select(a => Pick(a, "id", "kind", "connectionStringRef"));
        var bindings = integrations.Where(x => Text(x["kind"]) == "workflow").Select(x => new JsonObject
        {
            ["model"] = Clone(x["model"]),
            ["workflow"] = Clone(x["workflow"]?["workflowRef"]),
            ["taskQueue"] = Clone(x["workflow"]?["taskQueue"]),
        });

        return new JsonObject
        {
            ["format"] = Format,
            ["version"] = Version,
            ["sourceFingerprint"] = sourceFingerprint,
            ["domain"] = Pick(document["domain"] as JsonObject ?? [], "name", "namespace", "version", "description"),
            ["assets"] = Sorted(assets, "id"),
            ["models"] = Sorted(Items(document["models"]).Select(m => Model(m, versions, dbByModel)), "id"),
            ["services"] = Sorted(Items(document["services"]).Where(s => !s.ContainsKey("kind")).Select(Service), "id"),
            ["workflows"] = Sorted(Items(document["workflows"]).Select(w => (JsonObject)w.DeepClone()), "id"),
            ["workflowBindings"] = Sorted(bindings, "model"),
            ["authorization"] = Clone(document["authorization"]),
            ["federation"] = Clone(document["extensions"]?["foundgine.federation"]),
        };
    }

    public static string SnakeCase(string name)
    {
        var result = Regex.Replace(name, "([A-Z]+)([A-Z][a-z])", "$1_$2");
        return Regex.Replace(result, "([a-z0-9])([A-Z])", "$1_$2").ToLowerInvariant();
    }

    private static JsonObject Model(JsonObject model, Dictionary<string, List<string>> versions, Dictionary<string, JsonObject> dbByModel)
    {
        var version = Text(model["version"]);
        var identity = Text(model["name"]) + "@" + version;
        var semantic = model["semantic"] as JsonObject;
        var storage = dbByModel.TryGetValue(identity, out var db) ? Storage(model, db) : null;

        var properties = new JsonArray();
        foreach (var p in Items(model["properties"]))
            properties.Add((JsonNode)new JsonObject
            {
                ["name"] = Clone(p["name"]),
                ["type"] = Clone(p["type"]),
                ["nullable"] = p.ContainsKey("nullable") ? Clone(p["nullable"]) : false,
                ["semantic"] = p["semantic"]?.GetValueKind() != JsonValueKind.False,
                ["classification"] = Clone(p["classification"]),
                ["references"] = Clone(p["references"]),
                ["aliases"] = DistinctSorted(p["aliases"]),
                ["aliasWeights"] = Clone(p["aliasWeights"]),
            });

        var relationships = Items(semantic?["relationships"]).Select(r => new JsonObject
        {
            ["name"] = Clone(r["name"]),
            ["target"] = Resolve(Text(r["target"]), version, versions),
            ["cardinality"] = string.Equals(Text(r["cardinality"]), "many", StringComparison.OrdinalIgnoreCase) ? "many" : "one",
            ["sourceProperty"] = Clone(r["sourceProperty"]),
            ["targetProperty"] = Clone(r["targetProperty"]),
            ["aliases"] = DistinctSorted(r["aliases"]),
        });

        var operations = Items(model["operations"]).Select(o => Pick(o, "id", "type"));

        return new JsonObject
        {
            ["id"] = identity,
            ["name"] = Clone(model["name"]),
            ["version"] = Clone(model["version"]),
            ["type"] = TextOr(model["type"], "atomic"),
            ["service"] = Clone(model["ownership"]?["service"]),
            ["description"] = Clone(model["description"]),
            ["key"] = storage is null ? DefaultKey(model) : Clone(storage["key"]),
            ["aliases"] = DistinctSorted(semantic?["aliases"]),
            ["aliasWeights"] = Clone(semantic?["aliasWeights"]),
            ["properties"] = properties,
            ["relationships"] = Sorted(relationships, "name"),
            ["operations"] = Sorted(operations, "id"),
            ["storage"] = storage,
        };
    }

    private static JsonArray DefaultKey(JsonObject model)
    {
        var properties = Items(model["properties"]).ToList();
        var key = properties.Where(p => Text(p["classification"]) == "identifier").Select(p => Text(p["name"])).ToList();
        if (key.Count == 0 && properties.Any(p => Text(p["name"]) == "Id")) key.Add("Id");
        return Strings(key);
    }

    private static JsonObject Storage(JsonObject model, JsonObject db)
    {
        var key = db["key"] is JsonArray { Count: > 0 } declared ? (JsonArray)declared.DeepClone() : DefaultKey(model);
        var keyNames = key.Select(Text).ToHashSet(StringComparer.Ordinal);

        var columns = new JsonArray();
        foreach (var property in Items(model["properties"]))
        {
            var name = Text(property["name"]);
            var facets = db["columns"]?[name] as JsonObject;
            var mapped = db["propertyMappings"]?[name];
            if (mapped is JsonObject mapping) mapped = mapping["column"];
            var item = new JsonObject
            {
                ["property"] = name,
                ["column"] = TextOr(facets?["name"], TextOr(mapped, SnakeCase(name))),
                ["required"] = facets?.ContainsKey("required") == true ? Clone(facets["required"]) : keyNames.Contains(name),
            };
            foreach (var facet in new[] { "maxLength", "precision", "scale", "valueGeneration" })
                item[facet] = Clone(facets?[facet]);
            columns.Add((JsonNode)item);
        }

        var indexes = Items(db["indexes"]).Select(i => new JsonObject
        {
            ["name"] = Clone(i["name"]),
            ["properties"] = Clone(i["properties"]),
            ["unique"] = i.ContainsKey("unique") ? Clone(i["unique"]) : false,
        });
        var foreignKeys = Items(db["foreignKeys"]).Select(f => new JsonObject
        {
            ["name"] = Clone(f["name"]),
            ["properties"] = Clone(f["properties"]),
            ["references"] = Clone(f["references"]),
            ["onDelete"] = f.ContainsKey("onDelete") ? Clone(f["onDelete"]) : "restrict",
        });

        return new JsonObject
        {
            ["connectionRef"] = Clone(db["connectionRef"]),
            ["schema"] = TextOr(db["schema"], "public"),
            ["table"] = Clone(db["table"]),
            ["key"] = key,
            ["columns"] = columns,
            ["indexes"] = Sorted(indexes, "name"),
            ["foreignKeys"] = Sorted(foreignKeys, "name"),
        };
    }

    private static JsonObject Service(JsonObject service)
    {
        var persistence = service["persistence"] as JsonObject;
        var subscriptions = new JsonArray();
        foreach (var subscription in Items(service["subscriptions"])
                     .OrderBy(x => Text(x["model"]), StringComparer.Ordinal)
                     .ThenBy(x => Text(x["from"]), StringComparer.Ordinal))
            subscriptions.Add((JsonNode)Pick(subscription, "model", "from"));

        return new JsonObject
        {
            ["id"] = Clone(service["id"]),
            ["asset"] = Clone(persistence?["asset"]),
            ["dbContext"] = Clone(persistence?["dbContext"]),
            ["inbox"] = Clone(persistence?["inbox"]?["table"]),
            ["owns"] = Strings((service["owns"] as JsonArray ?? []).Select(Text).Order(StringComparer.Ordinal)),
            ["eventsTopic"] = Clone(service["events"]?["topic"]),
            ["subscriptions"] = subscriptions,
            ["composition"] = Clone(service["composition"]),
        };
    }

    private static string Resolve(string target, string sourceVersion, Dictionary<string, List<string>> versions)
    {
        var at = target.IndexOf('@');
        if (at >= 0)
        {
            if (versions.TryGetValue(target[..at], out var exact) && exact.Contains(target[(at + 1)..])) return target;
        }
        else if (versions.TryGetValue(target, out var known))
        {
            if (known.Contains(sourceVersion)) return target + "@" + sourceVersion;
            if (known.Count == 1) return target + "@" + known[0];
        }
        throw new ArgumentException($"relationship target '{target}' cannot be resolved to one model version.");
    }

    private static IEnumerable<JsonObject> Items(JsonNode? node) => (node as JsonArray)?.OfType<JsonObject>() ?? [];
    private static JsonNode? Clone(JsonNode? node) => node?.DeepClone();
    private static string Text(JsonNode? node) =>
        node is JsonValue value && value.GetValueKind() == JsonValueKind.String ? value.GetValue<string>() : string.Empty;
    private static string TextOr(JsonNode? node, string fallback) => Text(node) is { Length: > 0 } text ? text : fallback;

    private static JsonObject Pick(JsonObject source, params string[] fields)
    {
        var result = new JsonObject();
        foreach (var field in fields) result[field] = Clone(source[field]);
        return result;
    }

    private static JsonArray Strings(IEnumerable<string> values) =>
        new(values.Select(v => (JsonNode?)JsonValue.Create(v)).ToArray());

    private static JsonArray DistinctSorted(JsonNode? array) =>
        Strings((array as JsonArray ?? []).Select(Text).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal));

    private static JsonArray Sorted(IEnumerable<JsonObject> items, string key) =>
        new(items.OrderBy(x => Text(x[key]), StringComparer.Ordinal).Select(x => (JsonNode?)x).ToArray());

    /// <summary>Compact JSON with ordinally sorted keys and the same string escaping as the Python reference.</summary>
    public static string CanonicalJson(JsonNode? node)
    {
        var output = new StringBuilder();
        Write(node, output);
        return output.ToString();
    }

    private static void Write(JsonNode? node, StringBuilder output)
    {
        switch (node)
        {
            case null:
                output.Append("null");
                break;
            case JsonObject map:
                output.Append('{');
                var separator = "";
                foreach (var pair in map.OrderBy(x => x.Key, StringComparer.Ordinal))
                {
                    output.Append(separator);
                    Quote(pair.Key, output);
                    output.Append(':');
                    Write(pair.Value, output);
                    separator = ",";
                }
                output.Append('}');
                break;
            case JsonArray array:
                output.Append('[');
                for (var i = 0; i < array.Count; i++)
                {
                    if (i > 0) output.Append(',');
                    Write(array[i], output);
                }
                output.Append(']');
                break;
            default:
                if (node.GetValueKind() == JsonValueKind.String) Quote(node.GetValue<string>(), output);
                else output.Append(node.ToJsonString());
                break;
        }
    }

    private static void Quote(string value, StringBuilder output)
    {
        output.Append('"');
        foreach (var c in value)
        {
            switch (c)
            {
                case '"': output.Append("\\\""); break;
                case '\\': output.Append("\\\\"); break;
                case '\b': output.Append("\\b"); break;
                case '\t': output.Append("\\t"); break;
                case '\n': output.Append("\\n"); break;
                case '\f': output.Append("\\f"); break;
                case '\r': output.Append("\\r"); break;
                default:
                    if (c < 0x20) output.Append("\\u").Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                    else output.Append(c);
                    break;
            }
        }
        output.Append('"');
    }
}
