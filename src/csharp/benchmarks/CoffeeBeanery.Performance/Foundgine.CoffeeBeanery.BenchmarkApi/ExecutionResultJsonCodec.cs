using System.Buffers;
using System.Globalization;
using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Providers.Redis;
using Foundgine.Runtime;

namespace Foundgine.CoffeeBeanery.BenchmarkApi;

/// <summary>
/// <see cref="IRedisResultCacheCodec"/> for the benchmark API. It stores the part of an
/// <see cref="ExecutionResult"/> that result materialization needs (rows, cells, page info) and
/// deliberately drops Evidence / Receipt / Cache: they describe one execution, not the data, and the
/// benchmark materializer treats a null Evidence as "no evidence".
///
/// Values are written as: null -> JSON null, string -> JSON string, everything else -> [tag, value].
/// An unsupported CLR value type throws <see cref="NotSupportedException"/>; the caller treats that
/// as "uncacheable" and skips the store instead of failing the request.
/// Result handles are not used by the benchmark API and are rejected.
/// </summary>
internal sealed class ExecutionResultJsonCodec : IRedisResultCacheCodec
{
    public string SerializeResult(CachedResult result)
    {
        var buffer = new ArrayBufferWriter<byte>(16 * 1024);
        using (var w = new Utf8JsonWriter(buffer))
        {
            w.WriteStartObject();
            w.WriteNumber("cachedAt", result.CachedAt.UtcTicks);
            w.WriteNumber("expiresAt", result.ExpiresAt.UtcTicks);

            w.WriteStartArray("rows");
            foreach (var row in result.Result.Rows)
            {
                w.WriteStartObject();
                w.WriteStartObject("v");
                foreach (var pair in row.Values)
                {
                    w.WritePropertyName(pair.Key);
                    WriteValue(w, pair.Value);
                }

                w.WriteEndObject();

                if (row.Cells is { Count: > 0 })
                {
                    w.WriteStartArray("c");
                    foreach (var cell in row.Cells)
                    {
                        w.WriteStartArray();
                        w.WriteNumberValue(cell.Key.NodeId);
                        w.WriteNumberValue(cell.Key.EntityId.Value);
                        w.WriteNumberValue(cell.Key.FieldId.Value);
                        WriteValue(w, cell.Value);
                        w.WriteEndArray();
                    }

                    w.WriteEndArray();
                }

                w.WriteEndObject();
            }

            w.WriteEndArray();

            if (result.Result.PageInfo is { } page)
            {
                w.WriteStartObject("page");
                if (page.StartCursor is not null) w.WriteString("start", page.StartCursor);
                if (page.EndCursor is not null) w.WriteString("end", page.EndCursor);
                w.WriteBoolean("next", page.HasNextPage);
                w.WriteBoolean("prev", page.HasPreviousPage);
                w.WriteEndObject();
            }

            w.WriteEndObject();
        }

        return System.Text.Encoding.UTF8.GetString(buffer.WrittenSpan);
    }

    public CachedResult DeserializeResult(string payload)
    {
        using var document = JsonDocument.Parse(payload);
        var root = document.RootElement;

        var rows = new List<ExecutionRow>();
        foreach (var rowElement in root.GetProperty("rows").EnumerateArray())
        {
            var values = new Dictionary<string, object?>(StringComparer.Ordinal);
            foreach (var property in rowElement.GetProperty("v").EnumerateObject())
                values[property.Name] = ReadValue(property.Value);

            Dictionary<ExecutionCellKey, object?>? cells = null;
            if (rowElement.TryGetProperty("c", out var cellsElement))
            {
                cells = new Dictionary<ExecutionCellKey, object?>();
                foreach (var cell in cellsElement.EnumerateArray())
                {
                    var key = new ExecutionCellKey(
                        cell[0].GetInt32(),
                        new EntityId(cell[1].GetUInt64()),
                        new FieldId(cell[2].GetUInt64()));
                    cells[key] = ReadValue(cell[3]);
                }
            }

            rows.Add(new ExecutionRow(values, cells));
        }

        ExecutionPageInfo? pageInfo = null;
        if (root.TryGetProperty("page", out var page))
        {
            pageInfo = new ExecutionPageInfo(
                page.TryGetProperty("start", out var s) ? s.GetString() : null,
                page.TryGetProperty("end", out var e) ? e.GetString() : null,
                page.GetProperty("next").GetBoolean(),
                page.GetProperty("prev").GetBoolean());
        }

        return new CachedResult(
            new ExecutionResult(rows, pageInfo),
            new DateTimeOffset(root.GetProperty("cachedAt").GetInt64(), TimeSpan.Zero),
            new DateTimeOffset(root.GetProperty("expiresAt").GetInt64(), TimeSpan.Zero));
    }

    public string SerializeHandle(ResultHandle handle) =>
        throw new NotSupportedException("The benchmark API does not use result handles.");

    public ResultHandle DeserializeHandle(string payload) =>
        throw new NotSupportedException("The benchmark API does not use result handles.");

    private static void WriteValue(Utf8JsonWriter w, object? value)
    {
        switch (value)
        {
            case null:
                w.WriteNullValue();
                return;
            case string s:
                w.WriteStringValue(s);
                return;
        }

        w.WriteStartArray();
        switch (value)
        {
            case int v: w.WriteStringValue("i4"); w.WriteNumberValue(v); break;
            case long v: w.WriteStringValue("i8"); w.WriteNumberValue(v); break;
            case short v: w.WriteStringValue("i2"); w.WriteNumberValue(v); break;
            case bool v: w.WriteStringValue("b"); w.WriteBooleanValue(v); break;
            case Guid v: w.WriteStringValue("g"); w.WriteStringValue(v.ToString("D")); break;
            // decimal / double as invariant strings so no precision is lost in a JSON number round trip.
            case decimal v: w.WriteStringValue("d"); w.WriteStringValue(v.ToString(CultureInfo.InvariantCulture)); break;
            case double v: w.WriteStringValue("f8"); w.WriteStringValue(v.ToString("R", CultureInfo.InvariantCulture)); break;
            case float v: w.WriteStringValue("f4"); w.WriteStringValue(v.ToString("R", CultureInfo.InvariantCulture)); break;
            case DateTime v: w.WriteStringValue("dt"); w.WriteStringValue(v.ToString("O", CultureInfo.InvariantCulture)); break;
            case DateTimeOffset v: w.WriteStringValue("dto"); w.WriteStringValue(v.ToString("O", CultureInfo.InvariantCulture)); break;
            case byte[] v: w.WriteStringValue("by"); w.WriteStringValue(Convert.ToBase64String(v)); break;
            default:
                throw new NotSupportedException(
                    $"Result cache codec does not support CLR type '{value.GetType().FullName}'.");
        }

        w.WriteEndArray();
    }

    private static object? ReadValue(JsonElement element)
    {
        switch (element.ValueKind)
        {
            case JsonValueKind.Null:
                return null;
            case JsonValueKind.String:
                return element.GetString();
            case JsonValueKind.Array:
                var tag = element[0].GetString();
                var v = element[1];
                return tag switch
                {
                    "i4" => v.GetInt32(),
                    "i8" => v.GetInt64(),
                    "i2" => v.GetInt16(),
                    "b" => v.GetBoolean(),
                    "g" => Guid.Parse(v.GetString()!),
                    "d" => decimal.Parse(v.GetString()!, CultureInfo.InvariantCulture),
                    "f8" => double.Parse(v.GetString()!, CultureInfo.InvariantCulture),
                    "f4" => float.Parse(v.GetString()!, CultureInfo.InvariantCulture),
                    "dt" => DateTime.Parse(v.GetString()!, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind),
                    "dto" => DateTimeOffset.Parse(v.GetString()!, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind),
                    "by" => Convert.FromBase64String(v.GetString()!),
                    _ => throw new NotSupportedException($"Unknown cached value tag '{tag}'.")
                };
            default:
                throw new NotSupportedException($"Unexpected cached value kind '{element.ValueKind}'.");
        }
    }
}
