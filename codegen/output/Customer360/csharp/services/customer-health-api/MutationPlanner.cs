using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Foundgine.Federation.Sync;

namespace Foundgine.Federation.Stitching;

/// <summary>
/// Turns a request (<c>mutation</c> or natural-language <c>intent</c>, plus <c>input</c>) into ordered, fully bound steps.
/// Everything is checked before the first write: grounding, the caller's write claims, and the shape and types of every row.
/// It never writes. Port of the Java <c>MutationPlanner</c>.
/// </summary>
public static class MutationPlanner
{
    private static readonly Regex Word = new("[a-z0-9]+", RegexOptions.Compiled | RegexOptions.CultureInvariant);
    private static readonly Regex IdPattern = new(@"^[A-Za-z0-9._-]{1,64}\z", RegexOptions.Compiled | RegexOptions.CultureInvariant);
    private static readonly HashSet<string> RequestFields = new(["mutationId", "mutation", "intent", "input"], StringComparer.Ordinal);

    /// <summary><c>Status</c>: PLANNED, UNSUPPORTED, DENIED or INVALID.</summary>
    public sealed record Prepared(string Status, string Message, string? Mutation, string? MutationId, string? Fingerprint, IReadOnlyList<Step> Steps)
    {
        public bool Planned => Status == "PLANNED";
    }

    private sealed class Invalid(string message) : Exception(message);

    private static Prepared Refused(string status, string message) => new(status, message, null, null, null, []);

    public static Prepared Prepare(MutationPlan plan, JsonObject request, IReadOnlySet<string> claims)
    {
        try
        {
            var unknown = request.Select(p => p.Key).Where(k => !RequestFields.Contains(k)).OrderBy(k => k, StringComparer.Ordinal).ToList();
            if (unknown.Count > 0) throw new Invalid("unknown request fields [" + string.Join(", ", unknown) + "]");
            var named = Text(request, "mutation");
            var intent = Text(request, "intent");
            if (named is null && intent is null) throw new Invalid("give 'mutation' or 'intent'");

            JsonObject? mutation = null;
            var grounded = intent is null ? null : Normalize(plan, intent);
            foreach (var m in plan.Data["mutations"].Objects())
            {
                if (named is not null && named != m.StrOrNull("name")) continue;
                if (grounded is not null && !m["phrases"].Strings().Contains(grounded)) continue;
                mutation = m;
            }
            if (mutation is null) return Refused("UNSUPPORTED", "No declared mutation matches the request.");
            var needed = mutation["claims"].Strings().ToList();
            if (!needed.All(claims.Contains)) return Refused("DENIED", "The caller needs [" + string.Join(", ", needed) + "].");

            var id = Text(request, "mutationId");
            if (id is null || !IdPattern.IsMatch(id)) throw new Invalid("'mutationId' is required: 1-64 characters of A-Z a-z 0-9 . _ -");
            var steps = BuildSteps(mutation, Obj(request["input"], "input"));
            var name = mutation.Str("name");
            return new Prepared("PLANNED", "", name, id, Fingerprint(name, steps), steps);
        }
        catch (Invalid e)
        {
            return Refused("INVALID", e.Message);
        }
    }

    /// <summary>Lowercase words without the filler words; a phrase matches only the whole of it, so negations never ground.</summary>
    internal static string Normalize(MutationPlan plan, string intent)
    {
        if (intent.Length > 2000) throw new Invalid("intent must be at most 2000 characters");
        var filler = plan.Data["fillerWords"].Strings().ToHashSet(StringComparer.Ordinal);
        var words = new List<string>();
        foreach (Match m in Word.Matches(intent.ToLowerInvariant()))
            if (!filler.Contains(m.Value)) words.Add(m.Value);
        // A character outside a-z0-9 and punctuation would be dropped silently and could hide words such as a negation.
        foreach (var rune in intent.EnumerateRunes())
            if (rune.Value > 127 && Rune.IsLetterOrDigit(rune)) return "";
        return string.Join(" ", words);
    }

    private static List<Step> BuildSteps(JsonObject mutation, JsonObject input)
    {
        var nodes = mutation["nodes"].Objects().ToList();
        var names = nodes.Select(n => n.Str("name")).ToHashSet(StringComparer.Ordinal);
        var unknown = input.Select(p => p.Key).Where(k => !names.Contains(k)).OrderBy(k => k, StringComparer.Ordinal).ToList();
        if (unknown.Count > 0) throw new Invalid("unknown input [" + string.Join(", ", unknown) + "]");

        var bound = new Dictionary<string, Dictionary<string, object?>>(StringComparer.Ordinal);
        var steps = new List<Step>();
        foreach (var node in nodes)
        {
            var name = node.Str("name");
            var many = Bool(node, "many");
            var given = input[name];
            if (given is null && Bool(node, "optional")) continue;
            var items = new List<JsonObject>();
            if (many)
            {
                if (given is not JsonArray list || list.Count == 0) throw new Invalid(name + " must be a non-empty array");
                if (list.Count > node["maxItems"]!.GetValue<int>()) throw new Invalid(name + " has too many items");
                foreach (var item in list) items.Add(Obj(item, name + " item"));
            }
            else
            {
                // A node whose required properties are all bound may be left out of the input.
                items.Add(given is null ? new JsonObject() : Obj(given, name));
            }
            var keys = new HashSet<string>(StringComparer.Ordinal);
            for (var i = 0; i < items.Count; i++)
            {
                var id = many ? $"{name}[{i}]" : name;
                var row = Row(node, items[i], bound, id);
                var key = string.Join("\u001f", node["key"].Strings().Select(k => Convert.ToString(row.GetValueOrDefault(k), CultureInfo.InvariantCulture)));
                if (!keys.Add(key)) throw new Invalid(id + " repeats a key");
                if (!many) bound[name] = row;
                steps.Add(new Step(id, node.Str("service"), node.Str("model"), row));
            }
        }
        return steps;
    }

    private static Dictionary<string, object?> Row(JsonObject node, JsonObject item, Dictionary<string, Dictionary<string, object?>> bound, string id)
    {
        var bind = node["bind"] as JsonObject ?? new JsonObject();
        var columns = node["columns"].Objects().ToList();
        var properties = columns.Select(c => c.Str("property")).ToHashSet(StringComparer.Ordinal);
        foreach (var (key, _) in item)
        {
            if (!properties.Contains(key)) throw new Invalid($"{id}: unknown property '{key}'");
            if (bind.ContainsKey(key)) throw new Invalid($"{id}: '{key}' is set by the mutation and must not be sent");
        }

        var row = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var column in columns)
        {
            var property = column.Str("property");
            object? value;
            if (bind[property] is JsonObject source)
            {
                var from = source.Str("node");
                if (!bound.TryGetValue(from, out var boundRow))
                    throw new Invalid($"{id}.{property} is bound to '{from}', which has no row in this request");
                value = boundRow.GetValueOrDefault(source.Str("property"));
            }
            else
            {
                value = Scalar(item[property], $"{id}.{property}");
            }
            var type = column.Str("type");
            if (value is not null)
            {
                if (type == "string" && value is not string) throw new Invalid($"{id}.{property} must be a string");
                if ((type is "int32" or "int64") && value is decimal fraction && fraction != decimal.Truncate(fraction))
                    throw new Invalid($"{id}.{property} is not a valid {type}");
                try
                {
                    value = Values.Normalize(column, value);
                }
                catch (Exception e) when (e is FormatException or InvalidCastException or OverflowException or ArgumentException)
                {
                    throw new Invalid($"{id}.{property} is not a valid {type}");
                }
            }
            if (Bool(column, "required") && (value is null || value is "")) throw new Invalid($"{id}.{property} is required");
            row[property] = value;
        }
        return row;
    }

    private static object? Scalar(JsonNode? node, string what)
    {
        switch (node)
        {
            case null:
                return null;
            case JsonValue v:
                if (v.TryGetValue<string>(out var text)) return text;
                if (v.TryGetValue<bool>(out var flag)) return flag;
                if (v.TryGetValue<long>(out var whole)) return whole;
                if (v.TryGetValue<decimal>(out var number)) return number;
                throw new Invalid(what + " is not a supported value");
            default:
                throw new Invalid(what + " must be a scalar");
        }
    }

    private static string? Text(JsonObject request, string key)
    {
        var node = request[key];
        if (node is null) return null;
        if (node is JsonValue v && v.TryGetValue<string>(out var s) && !string.IsNullOrWhiteSpace(s)) return s;
        throw new Invalid($"'{key}' must be a non-empty string");
    }

    private static JsonObject Obj(JsonNode? node, string what) => node as JsonObject ?? throw new Invalid(what + " must be an object");

    private static bool Bool(JsonNode node, string key) => node[key] is JsonValue v && v.TryGetValue<bool>(out var b) && b;

    /// <summary>Canonical JSON text (sorted keys, compact) of a step's data: what travels in the workflow history and to the owner.</summary>
    public static string CanonicalData(IReadOnlyDictionary<string, object?> data)
    {
        var json = new JsonObject();
        foreach (var (key, value) in data) json[key] = Values.ToJson(value);
        return OutboxRelay.Canonical(json.ToJsonString());
    }

    /// <summary>The inverse of <see cref="CanonicalData"/>.</summary>
    public static Dictionary<string, object?> ParseData(string canonical)
    {
        var data = new Dictionary<string, object?>(StringComparer.Ordinal);
        foreach (var (key, value) in JsonNode.Parse(canonical)!.AsObject()) data[key] = Values.FromJson(value);
        return data;
    }

    private static string Fingerprint(string mutation, IReadOnlyList<Step> steps)
    {
        var array = new JsonArray();
        foreach (var s in steps)
            array.Add(new JsonObject { ["id"] = s.Id, ["model"] = s.Model, ["data"] = JsonNode.Parse(CanonicalData(s.Data)) });
        var text = mutation + OutboxRelay.Canonical(array.ToJsonString());
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text))).ToLowerInvariant();
    }
}
