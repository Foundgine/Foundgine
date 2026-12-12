using System.Globalization;
using System.Text.Json.Nodes;

namespace Foundgine.Federation.Sync;

/// <summary>
/// Canonical values. A model value has one canonical form that is used for event payloads, for comparing a row with a stored row and
/// for binding: strings, <see cref="long"/>, <see cref="bool"/>, and decimals/dates/timestamps as invariant text (no float drift).
/// Decimals, dates and timestamps are bound as text and cast in SQL, and read back as text, so no provider-specific CLR mapping
/// (Npgsql DateOnly, Decimal scale...) is involved.
/// </summary>
public static class Values
{
    /// <summary>A YAML/JSON/CLR value to the canonical form of the column's model type.</summary>
    public static object? Normalize(JsonNode column, object? value)
    {
        if (value is null) return null;
        var inv = CultureInfo.InvariantCulture;
        switch (column.Str("type"))
        {
            case "decimal":
                return (value is decimal d ? d : decimal.Parse(Convert.ToString(value, inv)!, NumberStyles.Float, inv)).ToString(inv);
            case "date":
                return value switch
                {
                    DateOnly o => o.ToString("yyyy-MM-dd", inv),
                    DateTime t => DateOnly.FromDateTime(t).ToString("yyyy-MM-dd", inv),
                    _ => DateOnly.ParseExact(Convert.ToString(value, inv)!, "yyyy-MM-dd", inv).ToString("yyyy-MM-dd", inv),
                };
            case "datetime":
                return Timestamp(value is DateTimeOffset dto ? dto
                    : DateTimeOffset.Parse(Convert.ToString(value, inv)!, inv, DateTimeStyles.AssumeUniversal));
            case "int32" or "int64":
                return Convert.ToInt64(value, inv);
            case "bool" or "boolean":
                return value is bool b ? b : string.Equals(Convert.ToString(value, inv), "true", StringComparison.OrdinalIgnoreCase);
            default:
                return Convert.ToString(value, inv);
        }
    }

    private static string Timestamp(DateTimeOffset t) => t.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss.FFFFFFF'Z'", CultureInfo.InvariantCulture);

    /// <summary>A value read with <see cref="ReadExpression"/> back to the canonical form.</summary>
    public static object? FromDb(JsonNode column, object? value) => value switch
    {
        null or DBNull => null,
        string s when column.Str("type") == "datetime" => Normalize(column, s),
        string s => s,
        bool b => b,
        _ => Convert.ToInt64(value, CultureInfo.InvariantCulture),
    };

    /// <summary>The SELECT expression of a column: decimals, dates and timestamps are read as text.</summary>
    public static string ReadExpression(JsonNode column)
    {
        var quoted = Sql.Q(column.Str("column"));
        return column.Str("type") is "decimal" or "date" or "datetime" ? $"CAST({quoted} AS text)" : quoted;
    }

    /// <summary>Adds a canonical value as a parameter, cast to the column's SQL type where it travels as text.</summary>
    public static string Bind(Args args, JsonNode column, object? value) => column.Str("type") switch
    {
        "decimal" => args.Add(value, "numeric"),
        "date" => args.Add(value, "date"),
        "datetime" => args.Add(value, "timestamptz"),
        _ => args.Add(value),
    };

    public static JsonNode? ToJson(object? value) => value switch
    {
        null => null,
        string s => JsonValue.Create(s),
        bool b => JsonValue.Create(b),
        long l => JsonValue.Create(l),
        int i => JsonValue.Create(i),
        _ => JsonValue.Create(Convert.ToString(value, CultureInfo.InvariantCulture)),
    };

    /// <summary>A JSON event value as a canonical object (strings, integers, booleans, null).</summary>
    public static object? FromJson(JsonNode? node)
    {
        if (node is not JsonValue v) return node?.ToJsonString();
        if (v.TryGetValue<string>(out var s)) return s;
        if (v.TryGetValue<bool>(out var b)) return b;
        if (v.TryGetValue<long>(out var l)) return l;
        return Convert.ToString(v.ToString(), CultureInfo.InvariantCulture);
    }

    public static JsonObject ToJson(JsonObject table, IReadOnlyDictionary<string, object?> row)
    {
        var json = new JsonObject();
        foreach (var column in table["columns"].Objects()) json[column.Str("property")] = ToJson(row.GetValueOrDefault(column.Str("property")));
        return json;
    }

    /// <summary>Both rows hold the same canonical values.</summary>
    public static bool Same(IReadOnlyDictionary<string, object?> a, IReadOnlyDictionary<string, object?> b) =>
        a.Count == b.Count && a.All(kv => b.TryGetValue(kv.Key, out var other) && Equals(kv.Value, other));

    public static string AggregateId(JsonObject table, IReadOnlyDictionary<string, object?> data) =>
        string.Join("|", table["key"].Strings().Select(k => Convert.ToString(data[k], CultureInfo.InvariantCulture)));
}
